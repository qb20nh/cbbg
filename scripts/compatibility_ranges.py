"""Check the exact declared ranges of packaged mods against published versions."""

import argparse
import csv
import hashlib
import io
import json
from pathlib import Path
import subprocess
import tomllib
import zipfile

from compatibility_catalog import Catalogs, RESOURCE_LOADER, entry
from runtime_catalog import ROOT, load_catalog, select_targets


def target_artifact(directory, target):
    owner = target.get('artifactOf', target['id'])
    directory = Path(directory)
    if (directory / owner / 'libs').is_dir():
        directory = directory / owner / 'libs'
    matches = list(directory.glob(f'cbbg-[0-9]*+mc{owner}.jar'))
    if len(matches) != 1:
        raise ValueError(f'Expected exactly one packaged JAR for {owner} in {directory}')
    return matches[0]


def unique(items):
    result = {}
    for name, value in items:
        if name in result:
            raise ValueError('Duplicate metadata key ' + name)
        result[name] = value
    return result


def artifact_requirements(payload):
    product = {'sha256': hashlib.sha256(payload).hexdigest(), 'embedded': {}, 'requirements': {}}

    def read(data, expected):
        with zipfile.ZipFile(io.BytesIO(data)) as jar:
            def metadata(path):
                return json.loads(entry(jar, path), object_pairs_hook=unique)

            paths = set(jar.namelist()) & {'fabric.mod.json', 'mcmod.info',
                                          'META-INF/mods.toml', 'META-INF/neoforge.mods.toml'}
            if len(paths) != 1:
                raise ValueError(f'Missing or ambiguous loader metadata for {expected}')
            path = paths.pop()
            syntax = 'fabric' if path == 'fabric.mod.json' else 'maven'
            if product.setdefault('syntax', syntax) != syntax:
                raise ValueError('Mismatched nested loader metadata')
            if syntax == 'fabric':
                mod = metadata(path)
                identity = mod['id']
                required = mod['depends']
                if expected != 'cbbg' and mod.get('jars'):
                    raise ValueError('Unexpected nested library in CBBG Lib')
                for nested in mod.get('jars', []):
                    read(entry(jar, nested['file'], 16 * 1024**2), 'cbbg_lib')
            elif path == 'mcmod.info':
                mod, = metadata(path)
                identity = mod['modid']
                required = unique(item.split('@', 1) for item in mod['requiredMods'])
                required['minecraft'] = '[' + mod['mcversion'] + ']'
            else:
                header = tomllib.loads(entry(jar, path).decode())
                mod, = header['mods']
                identity = mod['modId']
                dependencies = header.get('dependencies', {}).get(identity, [])
                required = unique((d['modId'], d['versionRange']) for d in dependencies
                                  if d.get('mandatory', d.get('type', 'required') == 'required'))
                if 'loaderVersion' in header:
                    required['language-loader'] = header['loaderVersion']
                if 'META-INF/jarjar/metadata.json' in jar.namelist():
                    items = metadata('META-INF/jarjar/metadata.json')['jars']
                    for item in items:
                        name = item['identifier']['artifact']
                        content = entry(jar, item['path'], 16 * 1024**2)
                        if name == 'com.qb20nh.cbbg.lib':
                            if expected != 'cbbg':
                                raise ValueError('Recursive CBBG Lib')
                            read(content, 'cbbg_lib')
                        if name in product['embedded']:
                            raise ValueError('Duplicate JarJar dependency ' + name)
                        product['embedded'][name] = item['version']['artifactVersion']
                        product['requirements'].setdefault('jarjar', {})[name] = item['version']['range']
            if identity != expected or identity in product['requirements']:
                raise ValueError('Unexpected mod ' + identity)
            product['requirements'][identity] = required
            if identity == 'cbbg':
                product['version'] = mod['version']
            else:
                product['embedded'][identity] = mod['version']

    read(payload, 'cbbg')
    if 'minecraft' not in product['requirements']['cbbg']:
        raise ValueError('Missing Minecraft requirement')
    if 'cbbg_lib' in product['requirements']['cbbg'] and 'cbbg_lib' not in product['embedded']:
        raise ValueError('Missing CBBG Lib')
    return product


def evaluate(java, classpath, checks):
    """Use the real loader parsers, including Maven unions and Fabric build suffixes."""
    ordered = sorted(set(checks))
    if any(not value or any(c in value for c in '\r\n\t') for check in ordered for value in check):
        raise ValueError('Invalid range or version')
    source = Path(__file__).with_name('CompatibilityVersions.java')
    data = ''.join('\t'.join(check) + '\n' for check in ordered)
    result = subprocess.run([java, '-Xmx96m', '-cp', classpath, source], input=data, text=True,
                            stdout=subprocess.PIPE, check=True)
    answers = result.stdout.splitlines()
    if set(answers) - {'0', '1'}:
        raise ValueError('Invalid version check result')
    return {key: value == '1' for key, value in zip(ordered, answers, strict=True)}


def loader_pairs(target, index):
    if target['loader'] == 'quilt':
        return sorted((version, info['fabric']) for version, info in index.quilt().items())
    return [(v, v) for v in sorted(index.versions(target, 'fabricloader'))]


def check_required(target, names):
    loader = target['loader']
    expected = {'minecraft'}
    if loader in ('fabric', 'quilt', 'legacy-fabric'):
        expected.update(('java', 'fabricloader'))
        if loader == 'legacy-fabric':
            expected.add(RESOURCE_LOADER)
        elif not names.intersection({'fabric', 'fabric-api'}):
            expected.add('fabric-api')
    elif loader == 'forge' and target['minecraft'] in ('1.7.10', '1.12.2'):
        expected.add('unimixins' if target['minecraft'] == '1.7.10' else 'mixinbooter')
    else:
        expected.add(loader)
    if expected - names:
        raise ValueError(f"Missing required metadata for {target['id']}: {sorted(expected - names)}")


def probe_target(target, minecraft, catalog):
    """Describe a smoke test without extending the supported catalog or rewriting the JAR."""
    owner = target.get('artifactOf', target['id'])
    pins = target['dependencies'].copy()
    if target['loader'] in ('fabric', 'quilt', 'legacy-fabric'):
        # Use the API built for this game, even when the loader is Quilt.
        sibling = next((t for t in catalog['targets'] if t['minecraft'] == minecraft
                        and t.get('artifactOf', t['id']) == owner and t['loader'] != 'quilt'), None)
        pins = {k: pins[k] for k in ('loader', 'loaderSha256') if k in pins}
        if sibling:
            pins['fabricApi'] = sibling['dependencies']['fabricApi']
    return dict(target, id=minecraft + '-' + target['loader'], minecraft=minecraft, artifactOf=owner,
                implemented=False, dependencies=pins, compatibilityProfiles={'none': target['backends']})


def probe_catalog(catalog, report):
    """Derive test-only aliases. Never replace an existing catalog entry or change supported targets."""
    targets = {t['id']: t for t in catalog['targets']}
    probes = {}
    for name, record in report.items():
        for game in record['extraMinecraft']:
            candidate = probe_target(targets[name], game, catalog)
            key = candidate['id']
            if key not in targets:
                if key in probes and probes[key]['artifactOf'] != candidate['artifactOf']:
                    raise ValueError('Multiple candidate JARs for ' + key)
                probes.setdefault(key, dict(candidate, probeOf=name))
    return dict(catalog, targets=[*targets.values(), *probes.values()])


def requirements(target, product, index):
    """Keep each declaration separate so that a nested library can narrow the shared range."""
    check_required(target, set(product['requirements']['cbbg']))
    rows = []
    for source, dependencies in product['requirements'].items():
        for name, spec in dependencies.items():
            if name in ('cbbg_lib', 'com.qb20nh.cbbg.lib'):
                versions = {product['embedded'][name]}
            else:
                versions = index.versions(target, name)
            if not versions:
                raise ValueError(f"No versions for {name} on {target['id']}")
            rows.append((source, name, spec, versions))
            if name == 'forge' and 'earlyNeoForge' in target['dependencies']:
                rows.append((source, 'early-neoforge', spec, index.versions(target, 'early-neoforge')))
    return rows


def version_key(version):
    base, _, _ = version.partition('+')
    release, _, qualifier = base.partition('-')
    if all(n.isdecimal() for n in release.split('.')):
        return tuple(map(int, release.split('.'))), not qualifier, version
    return (), False, version


def alternatives(syntax, spec):
    terms = spec if syntax == 'fabric' and isinstance(spec, list) else [spec]
    if not terms or not all(isinstance(term, str) and term.strip() for term in terms):
        raise ValueError(f'Invalid {syntax} requirement: {spec}')
    return terms


def declared_ranges(rows, syntax, matches):
    result = []
    allowed = {}
    for source, name, spec, versions in rows:
        terms = alternatives(syntax, spec)
        admitted = {v for v in versions if any(matches[syntax, term, v] for term in terms)}
        allowed.setdefault(name, set(versions)).intersection_update(admitted)
        result.append(dict(source=source, dependency=name, requirement=spec,
                           admitted=sorted(admitted, key=version_key),
                           rejected=sorted(versions - admitted, key=version_key)))
    return result, allowed


def extra_minecraft(target, catalog, allowed):
    """An artifact may have different advertised runtimes on Fabric and Quilt."""
    owner = target.get('artifactOf', target['id'])
    advertised = {t['minecraft'] for t in catalog['targets'] if t.get('implemented')
                  and t.get('artifactOf', t['id']) == owner and t['loader'] == target['loader']}
    return sorted(allowed['minecraft'] - advertised, key=version_key)


def module_checks(metadata, versions):
    for op in ('depends', 'breaks'):
        for name, groups in metadata.get(op, {}).items():
            for group in groups:
                yield op, name, [('fabric', term, v) for term in group for v in versions.get(name, [])]


def fabric_pairs(target, allowed, index):
    quilt = target['loader'] == 'quilt'
    api, = (dep for dep in ('fabric-api', 'fabric', RESOURCE_LOADER) if dep in allowed)
    apis = {v: index.fabric(RESOURCE_LOADER if api == RESOURCE_LOADER else 'fabric-api', v)
            for v in sorted(allowed[api], key=version_key)}
    for native, provided in loader_pairs(target, index):
        if provided not in allowed['fabricloader']:
            continue
        loader = index.quilt()[native] if quilt else index.fabric('fabric-loader', native)
        extras = loader.get('mixinextras', [])
        inputs = {'minecraft': [target['minecraft']], 'java': [str(target['java'])],
                  'fabricloader': [provided], 'mixinextras': extras}
        for version, meta in apis.items():
            reasons = []
            if api not in [meta['id'], *meta['provides']]:
                reasons.append('Missing ' + api)
            if 'mixinextras' in allowed and allowed['mixinextras'].isdisjoint(extras):
                reasons.append('Missing compatible MixinExtras')
            checks = [*module_checks(loader, inputs), *module_checks(meta, inputs)]
            yield dict(target=target['id'], minecraft=target['minecraft'], loader=target['loader'],
                       loader_version=native, fabricloader=provided, dependency=api, version=version,
                       reasons=reasons, checks=checks)


def forge_pairs(target, allowed, index):
    deps = target['dependencies']
    labels = [target['loader']]
    if 'earlyNeoForge' in deps:
        labels.append('early-neoforge')
    provider = next((name for name in ('unimixins', 'mixinbooter', 'mixinextras-forge')
                     if name in allowed), '')
    for loader in labels:
        # Old Forge mods declare their mixin provider but no Forge lower bound.
        versions = allowed[loader] if loader in allowed else index.versions(target, loader)
        for v in sorted(versions, key=version_key):
            for dep in sorted(allowed.get(provider, {''}), key=version_key):
                reasons = []
                if target['loader'] == 'forge' and 'language-loader' in allowed and v not in allowed['language-loader']:
                    reasons.append('JavaFML outside the declared range')
                yield dict(target=target['id'], minecraft=target['minecraft'], loader=loader,
                           loader_version=v, fabricloader='', dependency=provider, version=dep,
                           reasons=reasons, checks=[])


def evaluate_pairs(pairs, compare):
    results = compare(check for pair in pairs for _, _, group in pair['checks'] for check in group)
    for pair in pairs:
        errors = pair.pop('reasons')
        for op, name, group in pair.pop('checks'):
            if any(results[check] for check in group) == (op == 'breaks'):
                errors.append(f'{name} {op} ' + ' or '.join(sorted({c[1] for c in group})))
        pair['metadata'] = 'excluded' if errors else 'admitted'
        pair['reason'] = ', '.join(dict.fromkeys(errors))


def pinned_issues(target, product, allowed, pairs):
    deps = target['dependencies']
    checks = {'minecraft': target['minecraft'], 'java': str(target['java']), **product['embedded']}
    issues = [name + ' ' + version for name, version in checks.items()
              if name in allowed and version not in allowed[name]]
    loader = deps.get('loader') or deps.get('forge') or deps['forgeSdk'].split('-')[1]
    pins = {target['loader']: loader}
    if 'earlyNeoForge' in deps:
        pins['early-neoforge'] = deps['earlyNeoForge']
    required = {'unimixins': 'unimixins', 'mixinbooter': 'mixinBooter', 'mixinextras-forge': 'mixinExtras',
                'fabric': 'fabricApi', 'fabric-api': 'fabricApi'}
    for name, pin in pins.items():
        if not any(p['loader'] == name and p['loader_version'] == pin and p['metadata'] == 'admitted'
                   and (p['dependency'] not in required or p['version'] == deps.get(required[p['dependency']]))
                   for p in pairs):
            issues.append(f'No admitted combination for {name} {pin} with the pinned dependencies')
    return issues


def scan(catalog, targets, directory, index, compare):
    packages = {}
    plans = []
    for target in targets:
        file = target_artifact(directory, target)
        if file not in packages:
            product = artifact_requirements(file.read_bytes())
            if file.name != 'cbbg-' + product['version'] + '.jar':
                raise ValueError('Unexpected package version in ' + file.name)
            packages[file] = product
        product = packages[file]
        plans.append((target, product, requirements(target, product, index)))

    matches = compare((product['syntax'], term, v) for _, product, rows in plans
                      for _, _, spec, versions in rows for term in alternatives(product['syntax'], spec)
                      for v in versions)
    report = {}
    combinations = []
    grouped = []
    for target, product, rows in plans:
        records, allowed = declared_ranges(rows, product['syntax'], matches)
        pairs = list((fabric_pairs if product['syntax'] == 'fabric' else forge_pairs)(target, allowed, index))
        combinations.extend(pairs)
        grouped.append((target, product, records, allowed, pairs))
    evaluate_pairs(combinations, compare)
    for target, product, records, allowed, pairs in grouped:
        report[target['id']] = dict(
            sha256=product['sha256'], version=product['version'], requirements=records,
            embedded=product['embedded'], extraMinecraft=[] if 'probeOf' in target
            else extra_minecraft(target, catalog, allowed),
            pinnedIssues=pinned_issues(target, product, allowed, pairs),
            admittedPairs=sum(pair['metadata'] == 'admitted' for pair in pairs), checkedPairs=len(pairs))
    return report, combinations


def write_pairs(path, combinations):
    with path.open('w', encoding='utf-8', newline='') as f:
        fields = 'target minecraft loader loader_version fabricloader dependency version metadata reason'
        writer = csv.DictWriter(f, fields.split())
        writer.writeheader()
        writer.writerows(combinations)


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--targets', help='Comma-separated catalog IDs. Defaults to all implemented runtimes.')
    parser.add_argument('--jars', type=Path, default=ROOT / 'build/targets')
    parser.add_argument('--output', type=Path, default=ROOT / 'build/compatibility-ranges')
    parser.add_argument('--offline', action='store_true')
    parser.add_argument('--java', default='java')
    parser.add_argument('--classpath', required=True, help='Version parser classpath provided by Gradle')
    args = parser.parse_args()
    catalog = load_catalog()
    targets = select_targets(catalog, args.targets)
    if args.targets and any(not row.get('implemented') for row in targets):
        parser.error('Select only implemented targets')
    targets = [t for t in targets if t.get('implemented')]
    index = Catalogs(args.output / 'catalogs', args.offline, catalog)

    def compare(checks):
        return evaluate(args.java, args.classpath, checks)

    report, combinations = scan(catalog, targets, args.jars, index, compare)
    probes = probe_catalog(catalog, report)
    cases = [t for t in probes['targets'] if 'probeOf' in t]
    extra, pairs = scan(probes, cases, args.jars, index, compare) if cases else ({}, [])
    write_pairs(args.output / 'combinations.csv', combinations)
    write_pairs(args.output / 'coincidental.csv', pairs)
    (args.output / 'probe-targets.json').write_text(json.dumps(probes, indent=2) + '\n', encoding='utf-8')
    snapshot = dict(targets=report, probes=extra, sources=index.sources)
    (args.output / 'ranges.json').write_text(json.dumps(snapshot, indent=2, sort_keys=True) + '\n', encoding='utf-8')
    print(f'Checked {len(report)} runtimes and {len(combinations)} dependency combinations in {args.output}.')
    if cases:
        print(f'Checked {len(pairs)} combinations for {len(cases)} additional Minecraft/loader pairs.')
    print('These results describe package metadata. In-game verification is separate.')
    issues = [f'{key}: {issue}' for key, value in report.items() for issue in value['pinnedIssues']]
    if issues:
        raise SystemExit('\n'.join(issues))


if __name__ == '__main__':
    main()
