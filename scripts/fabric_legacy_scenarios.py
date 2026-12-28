"""Verify the fixed ordinary GL2 workload run by the packaged Legacy Fabric smoke driver."""
from parity_evidence import EvidenceError, read_json


LEGACY_CONFIG = {
    'mode': 'DISABLED', 'pixelFormat': 'RGBA16F', 'stbnSize': 16, 'stbnDepth': 8,
    'stbnSeed': 0, 'strength': 4, 'notifyChat': False, 'notifyToast': False,
}
LEGACY_OPTIONS = 'enableVsync:false\nmaxFps:120\nrenderDistance:4\npauseOnLostFocus:false\n'
LEGACY_EVIDENCE = ('initial-cbbg.json', 'initial-options.txt', 'optimized-presentation.json')
LEGACY_SCENARIO = 'legacy-presentation'
PAUSE_MENU_SCENARIO = 'legacy-pause-menu'
PAUSE_MENU_METADATA = 'cbbg:' + PAUSE_MENU_SCENARIO
RGBA8 = 0x8058
RGBA16F = 0x881A


def legacy_scenarios(metadata):
    if metadata.get('id') != 'cbbg_optimized_smoke':
        raise EvidenceError('Unexpected Legacy Fabric test driver')
    custom = metadata.get('custom', {})
    if not isinstance(custom, dict) or custom.get(PAUSE_MENU_METADATA, True) is not True:
        raise EvidenceError('Invalid Legacy Fabric pause-menu scenario declaration')
    return ([LEGACY_SCENARIO, PAUSE_MENU_SCENARIO] if PAUSE_MENU_METADATA in custom
            else [LEGACY_SCENARIO])


def legacy_result(evidence, log, exit_code, java, *, profile, expected):
    if exit_code != 0 or '########## GL ERROR' in log:
        raise EvidenceError('Legacy Fabric client or OpenGL draw failed')
    if profile == 'fpsplus' and '[FPSPlus Ver-D] Rewriting cos & sin' not in log:
        raise EvidenceError('FPSPlusLF was not active in the Legacy Fabric run')
    if (read_json(evidence / LEGACY_EVIDENCE[0]) != LEGACY_CONFIG
            or (evidence / LEGACY_EVIDENCE[1]).read_text() != LEGACY_OPTIONS):
        raise EvidenceError('Legacy Fabric initial workload differs')
    report = read_json(evidence / LEGACY_EVIDENCE[2])
    renderer = report.get('renderer')
    java_version = report.get('javaVersion')
    if (report.get('passed') is not True or not isinstance(renderer, str) or not renderer.strip()
            or not isinstance(java_version, str) or not java_version.startswith('1.8.0_')
            or f'version "{java_version}"' not in java['versionOutput']):
        raise EvidenceError('Invalid Legacy Fabric renderer or Java 8 report')
    _verify_presentation(report.get('phases'))
    if PAUSE_MENU_SCENARIO in expected and report.get('pauseMenuOpened') is not True:
        raise EvidenceError('Missing Legacy Fabric pause-menu settings result')
    return list(expected), {'backend': 'opengl', 'renderer': renderer, 'javaVersion': java_version}


def _verify_presentation(phases):
    expected = {
        'DISABLED': (RGBA8, False, False, False),
        'ENABLED': (RGBA16F, True, True, False),
        'DEMO': (RGBA16F, False, True, True),
        'RELOADED_DEMO': (RGBA16F, False, True, True),
        'RESTORED': (RGBA8, False, False, False),
    }
    if not isinstance(phases, dict) or phases.keys() != expected.keys():
        raise EvidenceError('Legacy Fabric presentation phases differ')
    for name, presentation in expected.items():
        _verify_phase(name, phases[name], presentation)


def _verify_phase(name, phase, expected):
    format_id, left_changed, right_changed, divider = expected
    if not isinstance(phase, dict):
        raise EvidenceError('Invalid Legacy Fabric presentation phase: ' + name)
    counts = phase.get('leftChangedPixels'), phase.get('rightChangedPixels')
    if (type(phase.get('format')) is not int or phase['format'] != format_id
            or any(type(count) is not int or not 0 <= count <= 256 for count in counts)
            or tuple(bool(count) for count in counts) != (left_changed, right_changed)
            or phase.get('invertedDivider') is not divider):
        raise EvidenceError('Legacy Fabric presentation differs: ' + name)
