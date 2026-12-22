import json
import tempfile
import unittest
from pathlib import Path
from unittest.mock import patch

import test_ui as fixture
from PySide6.QtCore import QPoint, Qt
from PySide6.QtTest import QTest
from PySide6.QtWidgets import QLineEdit, QMenu

from outward_app.core.models import ConnectionProfile
from outward_app.core.profile_layout import ProfileGroup, ProfileLayout
from outward_app.core.storage import JsonStore
from outward_app.ui.dialogs import ProfileDialog


def profile(name):
    return ConnectionProfile.create(name, fixture.SHADOWSOCKS_LINK)


class LayoutTests(unittest.TestCase):
    def test_legacy_and_grouped_profile_round_trip(self):
        with tempfile.TemporaryDirectory() as temp:
            path = Path(temp)
            store = JsonStore(path / 'profiles.json', path / 'settings.json')
            a, b, c = map(profile, 'ABC')
            store.save_profiles([a, b])
            layout = store.load_profile_layout(store.load_profiles())
            self.assertEqual(layout.ungrouped.profiles, [a.id, b.id])
            group = ProfileGroup('Работа', collapsed=True)
            layout.groups.append(group)
            layout.move([b.id], group)
            layout.toggle_pin(b.id)
            layout.ungrouped.collapsed = True
            store.save_profile_layout(layout)
            store.upsert_profile(c, group_id=group.id)
            store.mark_used(b.id)
            c.name = 'Updated'
            store.upsert_profile(c)
            reopened = JsonStore(store.profiles_file, store.settings_file)
            profiles = reopened.load_profiles()
            self.assertEqual([p.name for p in profiles], ['Updated', 'A', 'B'])
            self.assertIsNotNone(profiles[2].last_used_at)
            result = reopened.load_profile_layout(profiles)
            self.assertEqual(result.groups[0].profiles, [b.id, c.id])
            self.assertTrue(result.groups[0].collapsed and result.ungrouped.collapsed)
            self.assertEqual(result.pinned, [b.id])
            reopened.delete_profile(b.id)
            result = reopened.load_profile_layout(reopened.load_profiles())
            self.assertFalse(result.pinned)
            self.assertEqual(result.groups[0].profiles, [c.id])
            self.assertNotIn(b.id, json.dumps(json.loads(store.profiles_file.read_text('utf-8'))['layout']))
            result.remove_group(result.groups[0])
            self.assertEqual(result.ungrouped.profiles, [a.id, c.id])

    def test_normalize_stale_and_duplicate_ids_and_pin_limit(self):
        profiles = list(map(profile, 'ABCDEF'))
        ids = [p.id for p in profiles]
        layout = ProfileLayout.from_dict({
            'groups': [{'id': 'g', 'name': 'A', 'profiles': ['missing', ids[0], ids[0]]},
                       {'id': 'h', 'name': 'B', 'profiles': ids[:2]}],
            'pinned': [None, 'missing', ids[2], *ids],
        }, profiles)
        self.assertEqual(layout.groups[0].profiles, ids[:1])
        self.assertEqual(layout.groups[1].profiles, ids[1:2])
        self.assertEqual(layout.ungrouped.profiles, ids[2:])
        layout.toggle_pin(ids[5])
        self.assertEqual(layout.pinned, [ids[2], ids[0], ids[1], ids[3], ids[4]])
        layout.toggle_pin(ids[0])
        layout.toggle_pin(ids[5])
        self.assertEqual(layout.pinned, [ids[2], ids[1], *ids[3:]])


class GroupUiTests(unittest.TestCase):
    @classmethod
    def setUpClass(cls):
        fixture.UiTests.setUpClass()

    def setUp(self):
        self.case = fixture.UiTests()
        self.addCleanup(self.case.doCleanups)
        self.w = self.case.window()
        self.page = self.w.profiles_page
        self.w.store.profiles = list(map(profile, 'ABCDEF'))
        self.ids = [p.id for p in self.w.store.profiles]
        self.a = ProfileGroup('Работа', profiles=self.ids[:3])
        self.b = ProfileGroup('Резерв', profiles=self.ids[3:5])
        self.w.store.save_profile_layout(ProfileLayout([self.a, self.b]))
        self.w._load_profiles()
        self.case.settle(self.w)
        self.w.profiles_button.click()
        self.case.settle(self.w)

    def visible_ids(self):
        sidebar = self.w.profile_list
        return [item.data(Qt.ItemDataRole.UserRole) for item in map(sidebar.item, range(sidebar.count()))
                if not item.isHidden() and item.data(Qt.ItemDataRole.UserRole)]

    def test_sidebar_pin_collapse_restart_and_unpin(self):
        first, second = self.ids[1:3]
        self.w._toggle_pin(second)
        self.w._toggle_pin(first)
        self.case.settle(self.w)
        self.assertEqual(self.visible_ids(), [second, first, self.ids[0], *self.ids[3:]])
        sidebar = self.w.profile_list
        header = sidebar.itemWidget(sidebar.item(3))
        QTest.mouseClick(header, Qt.MouseButton.LeftButton)
        self.w._load_profiles()
        self.assertEqual(self.visible_ids(), [second, first, *self.ids[3:]])
        self.w._toggle_pin(second)
        self.assertEqual(self.visible_ids(), [first, *self.ids[3:]])
        sidebar.itemWidget(sidebar.item(2)).click()
        self.w._toggle_pin(first)
        self.assertEqual(self.visible_ids(), self.ids)
        self.assertEqual(self.w._route, 'profiles')
        self.page.back.click()
        self.assertEqual(self.w._route, 'home')

    def test_limit_disables_sixth_action(self):
        self.w.profile_layout.pinned = self.ids[:5]
        self.w.save_profile_layout()
        self.w.profile_list.setCurrentRow(self.w.profile_list.count() - 1)
        class TestMenu(QMenu):
            def exec(self, position):
                return None

        menu = TestMenu(self.w)
        with patch.object(fixture.ui, 'QMenu', return_value=menu):
            self.w._profile_menu(QPoint())
            action = menu.actions()[0]
            self.assertFalse(action.isEnabled())
            self.assertIn('5', action.text())

    def test_write_failure_keeps_last_saved_order_and_connection(self):
        connection = self.w.controller.collection.system
        original = connection.profile_id
        with patch.object(self.w.store, 'save_profile_layout', side_effect=OSError()), \
                patch.object(fixture.ui.QMessageBox, 'warning') as warning:
            self.w._toggle_pin(self.ids[-1])
        warning.assert_called_once()
        self.assertEqual(self.visible_ids(), self.ids)
        self.assertFalse(self.w.profile_layout.pinned)
        self.assertEqual(connection.profile_id, original)

    def drag(self, grip, destination):
        button = Qt.MouseButton.LeftButton
        pos = grip.mapFromGlobal(destination.mapToGlobal(destination.rect().bottomLeft()))
        QTest.mousePress(grip, button)
        QTest.mouseMove(grip, pos)
        self.assertTrue(self.page.marker.isVisible())
        QTest.mouseRelease(grip, button, pos=pos)
        self.case.settle(self.w)
        self.assertFalse(self.page.marker.isVisible())

    def test_mouse_drag_profiles_between_and_within_groups_and_reorder_groups(self):
        page = self.page
        a, b, c, d, e, f = self.ids
        self.drag(page.grips[self.a.id, a], page.grips[self.a.id, b])
        self.assertEqual(page.model.groups[0].profiles, [b, a, c])
        self.drag(page.grips[self.a.id, a], page.grips[self.b.id, d])
        self.assertEqual(page.model.groups[1].profiles, [d, a, e])
        self.drag(page.grips[self.a.id, None], page.cards[1][0])
        self.w._load_profiles()
        self.assertEqual(self.visible_ids(), [d, a, e, b, c, f])
        QTest.keyClick(page.grips[self.b.id, a], Qt.Key.Key_Up, Qt.KeyboardModifier.AltModifier)
        self.assertEqual(self.visible_ids(), [a, d, e, b, c, f])

    def test_create_group_add_and_remove(self):
        def create(dialog):
            self.assertFalse(dialog.submit.isEnabled())
            edit = dialog.findChild(QLineEdit)
            edit.setText('  работа ')
            self.assertFalse(dialog.submit.isEnabled())
            edit.setText('Новая')
            return dialog.submit.isEnabled()

        with patch.object(self.w, '_exec_profile_dialog', side_effect=create):
            self.page.create.click()
        group = self.page.model.groups[-1]
        self.assertEqual(group.name, 'Новая')

        def choose(dialog):
            for key in (self.ids[0], self.ids[-1]):
                dialog.choices[key][0].click()
            self.assertIn(self.a.name, dialog.hint.text())
            return True

        with patch.object(self.w, '_exec_profile_dialog', side_effect=choose):
            self.page.add_profiles(group)
        self.assertEqual(set(group.profiles), {self.ids[0], self.ids[-1]})
        self.assertNotIn(self.ids[0], self.page.model.groups[0].profiles)
        self.page.remove(self.ids[0])
        self.assertEqual(self.page.model.ungrouped.profiles, self.ids[:1])

    def test_optional_group_only_when_groups_exist(self):
        self.assertIsNone(self.case.track(ProfileDialog()).group_combo)
        long_name = 'Длинное имя группы ' * 4
        dialog = self.case.track(ProfileDialog(groups=[ProfileGroup(long_name)]))
        self.case.settle(dialog)
        dialog.group_combo.setCurrentIndex(1)
        self.assertEqual(dialog.group_combo.toolTip(), long_name)
        self.assertLessEqual(dialog.form.width(), dialog.form_scroll.viewport().width())
        with tempfile.TemporaryDirectory() as temp:
            path = Path(temp)
            self.w.store = JsonStore(path / 'profiles.json', path / 'settings.json')
            self.w.store.save_profiles(self.w.profiles)
            self.w.save_profile_layout()

            def submit(dialog):
                self.assertEqual(dialog.group_combo.currentData(), '')
                self.assertEqual(dialog.group_combo.count(), 3)
                dialog.group_combo.setCurrentIndex(2)
                dialog.link_edit.setText(fixture.SHADOWSOCKS_LINK)
                dialog.name_edit.setText('New')
                dialog.accept()
                return dialog.result()

            with patch.object(self.w, '_exec_profile_dialog', side_effect=submit):
                self.w.add_profile()
            self.assertEqual(self.w.profiles[0].name, 'New')
            self.assertEqual(self.w.profile_layout.groups[1].profiles[-1], self.w.profiles[0].id)
