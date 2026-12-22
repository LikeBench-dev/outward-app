import tempfile
import unittest
from pathlib import Path
from unittest.mock import Mock, patch

import test_sessions as fixtures
from outward_app.core.models import ConnectionProfile, SavedConnection


class FailoverTests(unittest.TestCase):
    def setUp(self):
        directory = Path(self.enterContext(tempfile.TemporaryDirectory()))
        self.clock = self.enterContext(patch('outward_app.core.sessions.time')).monotonic
        self.clock.return_value = 100
        case = fixtures.SessionTests()
        self.addCleanup(case.doCleanups)
        self.controller, self.primary = case.controller(directory)
        self.entry = self.controller.entries['system']
        self.first, self.second, self.other = [
            ConnectionProfile.create(name, fixtures.LINK) for name in ('A', 'B', 'C')]
        for profile in (self.first, self.second, self.other):
            self.controller.profiles[profile.id] = profile
        self.ids = [self.second.id, self.first.id]
        self.controller.configure('system', failover_enabled=True, fallback_profile_ids=self.ids)
        self.attempts = []
        self.down = set()

        def connect(profile, dns, cancel):
            self.attempts.append(profile.id)
            if profile.id in self.down:
                raise OSError('unreachable')

        self.controller.vpn_factory = lambda: Mock(latency=25, connect=connect, is_running=lambda: True)

    def start(self):
        self.controller.start('system')
        fixtures.wait_for(lambda: self.entry.view.status == 'connected')

    def check(self, latency):
        self.entry.manager.heartbeat.return_value = latency
        self.controller._check(self.entry, self.entry.view.generation)

    def test_persistence_primary_change_and_validation(self):
        legacy = SavedConnection.from_dict({'kind': 'system', 'id': 'system'})
        self.assertFalse(legacy.failover_enabled)
        self.assertEqual(legacy.fallback_profile_ids, [])
        stored = self.controller.store.load_connections(self.controller.settings).system
        self.assertEqual(stored.fallback_profile_ids, self.ids)
        self.assertTrue(stored.failover_enabled)
        for ids in ([], [self.primary.id], [self.first.id] * 2, ['unknown'], 'profile'):
            with self.assertRaises(ValueError):
                self.controller.configure('system', fallback_profile_ids=ids)
        with self.assertRaises(ValueError):
            self.controller.configure(self.controller.collection.windows[0].id, fallback_profile_ids=self.ids)
        self.controller.configure('system', profile_id=self.second.id)
        self.assertEqual(self.entry.view.connection.fallback_profile_ids, [self.first.id])
        self.controller.configure('system', profile_id=self.first.id)
        self.assertFalse(self.entry.view.connection.failover_enabled)

    def test_brief_failure_recovers_in_place_and_resets_deadline(self):
        self.start()
        self.check(None)
        self.assertEqual(self.entry.failover_at, 130)
        self.clock.return_value = 120
        self.check(None)
        self.assertEqual(self.entry.view.status, 'connected')
        self.clock.return_value = 130
        self.check(17)
        self.assertIsNone(self.entry.failover_at)
        self.assertEqual(self.entry.view.message, '')
        self.check(None)
        self.assertEqual(self.entry.failover_at, 160)
        self.assertEqual(self.attempts, [self.primary.id])

    def test_order_and_sticky_backup_until_manual_restart(self):
        self.start()
        self.down.add(self.second.id)
        self.check(None)
        self.clock.return_value = 130
        self.check(None)
        fixtures.wait_for(lambda: self.entry.view.status == 'connected')
        self.assertEqual(self.attempts, [self.primary.id, *self.ids])
        self.assertEqual(self.entry.view.runtime.profile_id, self.first.id)
        self.assertEqual(self.controller.store.load_connections(self.controller.settings).system.profile_id,
                         self.primary.id)
        self.controller.stop('system', restart=True)
        fixtures.wait_for(lambda: self.entry.view.status == 'connected')
        self.assertEqual(self.attempts[-1], self.first.id)
        self.controller.stop('system')
        fixtures.wait_for(lambda: self.entry.view.status == 'offline')
        self.start()
        self.assertEqual(self.attempts[-1], self.primary.id)

    def test_offline_round_waits_one_minute_and_manual_stop_cancels(self):
        self.start()
        self.check(None)
        self.controller.network_reader = Mock(side_effect=OSError('offline'))
        self.clock.return_value = 130
        self.controller._check(self.entry, self.entry.view.generation)
        fixtures.wait_for(lambda: self.entry.retry_at == 190)
        self.assertEqual(self.entry.view.status, 'reconnecting')
        self.assertEqual(self.entry.remaining, [self.primary.id, *self.ids])
        self.controller.stop('system')
        fixtures.wait_for(lambda: self.entry.view.status == 'offline')
        self.assertIsNone(self.entry.failover_at)
        self.assertFalse(self.entry.remaining)

    def test_dead_tunnel_retries_same_profile_before_deadline(self):
        self.start()
        self.entry.manager.is_running = lambda: False
        self.down.add(self.primary.id)
        self.controller._check(self.entry, self.entry.view.generation)
        fixtures.wait_for(lambda: self.entry.view.status == 'reconnecting')
        self.assertEqual(self.attempts, [self.primary.id] * 2)
        self.assertLess(self.entry.retry_at, 130)
        self.clock.return_value = 130
        fixtures.wait_for(lambda: self.entry.view.status == 'connected')
        self.assertEqual(self.attempts[-1], self.second.id)

    def test_exhausted_backups_resume_in_order_after_pause(self):
        self.start()
        self.down.update([self.primary.id, *self.ids])
        self.check(None)
        self.clock.return_value = 130
        self.check(None)
        fixtures.wait_for(lambda: self.entry.retry_at == 190)
        self.assertEqual(self.attempts, [self.primary.id, *self.ids])
        self.down.remove(self.second.id)
        self.clock.return_value = 190
        fixtures.wait_for(lambda: self.entry.view.status == 'connected', timeout=4)
        self.assertEqual(self.attempts, [self.primary.id, *self.ids, self.primary.id, self.second.id])

    def test_failed_cleanup_prevents_switch(self):
        self.start()
        self.entry.manager.stop.side_effect = [OSError('cleanup'), None]
        self.check(None)
        self.clock.return_value = 130
        self.check(None)
        fixtures.wait_for(lambda: self.entry.view.status == 'error')
        self.assertEqual(self.attempts, [self.primary.id])
        self.assertIn('cleanup', self.entry.view.message)

    def test_initial_failure_does_not_use_reserves(self):
        self.down.add(self.primary.id)
        self.controller.start('system')
        fixtures.wait_for(lambda: self.entry.view.status == 'error')
        self.assertEqual(self.attempts, [self.primary.id])
