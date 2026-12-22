"""Sidebar order is independent of connection assignments and failover order."""
from __future__ import annotations

from dataclasses import dataclass, field
from uuid import uuid4


PIN_LIMIT = 5


@dataclass
class ProfileGroup:
    name: str = ""
    id: str = field(default_factory=lambda: str(uuid4()))
    profiles: list[str] = field(default_factory=list)
    collapsed: bool = False


@dataclass
class ProfileLayout:
    groups: list[ProfileGroup] = field(default_factory=list)
    ungrouped: ProfileGroup = field(default_factory=lambda: ProfileGroup(id=""))
    pinned: list[str] = field(default_factory=list)

    @classmethod
    def from_dict(cls, data, profiles) -> ProfileLayout:
        layout = cls()
        if not isinstance(data, dict):
            data = {}
        available = {profile.id for profile in profiles}

        def claim(ids, remaining):
            result = []
            if isinstance(ids, list):
                for key in ids:
                    if isinstance(key, str) and key in remaining:
                        result.append(key)
                        remaining.remove(key)
            return result

        layout.pinned = claim(data.get("pinned"), available.copy())[:PIN_LIMIT]
        groups = data.get("groups")
        seen = set()
        for raw in groups if isinstance(groups, list) else []:
            if not isinstance(raw, dict):
                continue
            key, name = raw.get("id"), raw.get("name")
            if not isinstance(key, str) or not key or key in seen or not isinstance(name, str) or not name.strip():
                continue
            seen.add(key)
            layout.groups.append(ProfileGroup(name, key, claim(raw.get("profiles"), available),
                                              raw.get("collapsed") is True))
        raw = data.get("ungrouped")
        if isinstance(raw, dict):
            layout.ungrouped.profiles = claim(raw.get("profiles"), available)
            layout.ungrouped.collapsed = raw.get("collapsed") is True
        # Legacy profiles and newly imported profiles keep their original order.
        layout.ungrouped.profiles[:0] = [p.id for p in profiles if p.id in available]
        return layout

    def toggle_pin(self, key: str) -> None:
        if key in self.pinned:
            self.pinned.remove(key)
        elif len(self.pinned) < PIN_LIMIT:
            self.pinned.append(key)

    def move(self, keys: list[str], target: ProfileGroup, before: str | None = None) -> None:
        if before in keys:
            return
        moving = set(keys)
        for group in [*self.groups, self.ungrouped]:
            group.profiles[:] = [key for key in group.profiles if key not in moving]
        index = target.profiles.index(before) if before else len(target.profiles)
        target.profiles[index:index] = keys

    def remove_group(self, group: ProfileGroup) -> None:
        self.groups.remove(group)
        self.ungrouped.profiles.extend(group.profiles)
        if not self.groups:
            self.ungrouped.collapsed = False
