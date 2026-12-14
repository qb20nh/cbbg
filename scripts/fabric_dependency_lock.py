"""Check the catalog-selected external mod jars before a local Fabric probe."""

import hashlib
from pathlib import Path


def verify_gametest_api(target, path, lock):
    entry = lock.get('gametestApi', {})
    if entry.get('fabricApiPin') != target['dependencies']['fabricApi']:
        raise ValueError('Gametest API lock/catalog mismatch')
    with Path(path).open('rb') as stream:
        digest = hashlib.file_digest(stream, 'sha256').hexdigest()
    if digest != entry.get('sha256'):
        raise ValueError('Gametest API checksum mismatch')


def locked_dependencies(target, profile, lock):
    if lock.get('schemaVersion') != 1 or lock.get('target') != target['id']:
        raise ValueError('Dependency lock target/schema mismatch')
    if profile not in target['compatibilityProfiles']:
        raise ValueError('Unknown compatibility profile')
    effective_pins = {**target['dependencies'],
                      **target.get('compatibilityDependencyOverrides', {}).get(profile, {})}
    aliases = {name.lower(): name for name in lock['dependencies']}
    selected = set() if profile == 'none' else set(profile.split('+'))
    if 'iris' in selected or 'sulkan' in selected:
        selected.add('sodium')
    if 'renderscale' in selected:
        selected.add('clothconfig')
    if 'chatpatches' in selected and 'yacl' in effective_pins:
        selected.add('yacl')
    selected.add('fabricapi')
    if not selected <= aliases.keys():
        raise ValueError('Missing dependency lock entries')
    required = {aliases[name] for name in selected}
    entries = {}
    for name in sorted(required):
        entry = lock['dependencies'][name]
        pin = effective_pins.get(name)
        if entry['pin'] != pin:
            alternative = entry.get('alternatives', {}).get(pin)
            if alternative is None:
                raise ValueError('Dependency lock catalog pin mismatch: ' + name)
            entry = dict(alternative, pin=pin)
        entries[name] = entry
    return entries


def verify_dependencies(target, profile, paths, lock):
    entries = locked_dependencies(target, profile, lock)
    if set(paths) != set(entries):
        raise ValueError('Missing or extra selected mod dependencies')
    for name, entry in entries.items():
        with Path(paths[name]).open('rb') as stream:
            digest = hashlib.file_digest(stream, 'sha256').hexdigest()
        if digest != entry['sha256']:
            raise ValueError('Dependency checksum mismatch: ' + name)
        if name == 'vulkanMod':
            with Path(paths[name]).open('rb') as stream:
                pinned = hashlib.file_digest(stream, 'sha512').hexdigest()
            if pinned != target['dependencies'].get('vulkanModSha512'):
                raise ValueError('VulkanMod differs from the catalog pin')
