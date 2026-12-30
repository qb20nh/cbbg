"""Published versions and the dependency metadata supplied by loader and API JARs."""

from contextlib import closing
from functools import cache
import hashlib
from http.client import HTTPSConnection
import io
import json
from pathlib import Path
import re
from urllib.parse import urlsplit
import zipfile

from defusedxml.ElementTree import fromstring

from runtime_catalog import load_catalog


FABRIC = 'https://maven.fabricmc.net/net/fabricmc/'
LEGACY = 'https://repo.legacyfabric.net/legacyfabric/net/legacyfabric/legacy-fabric-api/'
NEO = 'https://maven.neoforged.net/releases/net/neoforged/'
EXTRAS = 'https://repo.maven.apache.org/maven2/io/github/llamalad7/'
QUILT = 'https://maven.quiltmc.org/repository/release/org/quiltmc/quilt-loader/'
MODRINTH = 'https://api.modrinth.com/v2/project/'
RESOURCE_LOADER = 'legacy-fabric-resource-loader-v1'
MAVEN = {
    'forge': 'https://maven.minecraftforge.net/net/minecraftforge/forge',
    'early-neoforge': NEO + 'forge',
    'neoforge': NEO + 'neoforge',
    'language-loader': NEO + 'fancymodloader/loader',
    'fabric-api': FABRIC + 'fabric-api/fabric-api',
    RESOURCE_LOADER: LEGACY + RESOURCE_LOADER,
    'mixinextras': EXTRAS + 'mixinextras-fabric',
    'mixinextras-forge': EXTRAS + 'mixinextras-forge',
    'mixinbooter': 'https://maven.cleanroommc.com/zone/rong/mixinbooter',
}
STABLE = re.compile(r'\d+(?:\.\d+)+(?:\+[\d.]+)?')


def download(url, limit=16 * 1024**2):
    parts = urlsplit(url)
    if parts.scheme != 'https' or not parts.hostname or parts.netloc != parts.hostname or parts.fragment:
        raise ValueError('Expected an HTTPS catalog URL without credentials or a custom port')
    path = parts.path + ('?' + parts.query if parts.query else '')
    with closing(HTTPSConnection(parts.hostname, timeout=45)) as connection:
        connection.request('GET', path, headers={'User-Agent': 'qb20nh/cbbg compatibility scanner'})
        response = connection.getresponse()
        if response.status != 200:
            raise ValueError(f'HTTP {response.status} for {url}')
        data = response.read(limit + 1)
    if not data or len(data) > limit:
        raise ValueError('Invalid size for ' + url)
    return data


def entry(jar, name, limit=1024**2):
    if name not in jar.namelist():
        raise ValueError('Missing archive entry ' + name)
    if jar.namelist().count(name) != 1 or jar.getinfo(name).file_size > limit:
        raise ValueError('Duplicate or oversized archive entry ' + name)
    return jar.read(name)


def fabric_metadata(data):
    """Keep each nested module's disjunction separate. All modules must agree."""
    result = {'depends': {}, 'breaks': {}, 'mixinextras': []}
    pending = [data]
    remaining = 64 * 1024**2 - len(data)
    while pending:
        payload = pending.pop()
        with zipfile.ZipFile(io.BytesIO(payload)) as jar:
            mod = json.loads(entry(jar, 'fabric.mod.json'))
            if 'id' not in result:
                result.update(id=mod['id'], version=mod['version'], provides=mod.get('provides', []))
            if mod['id'] == 'mixinextras':
                result['mixinextras'].append(mod['version'])
            for op in ('depends', 'breaks'):
                for name, spec in mod.get(op, {}).items():
                    if name in ('minecraft', 'java', 'fabricloader', 'mixinextras'):
                        group = spec if isinstance(spec, list) else [spec]
                        clauses = result[op].setdefault(name, [])
                        if group not in clauses:
                            clauses.append(group)
            for nested in mod.get('jars', []):
                inner = entry(jar, nested['file'], remaining)
                remaining -= len(inner)
                pending.append(inner)
    return result


def quilt_metadata(data):
    with zipfile.ZipFile(io.BytesIO(data)) as jar:
        header = json.loads(entry(jar, 'quilt.mod.json'))['quilt_loader']
        provided, = (v['version'] for v in header['provides']
                     if isinstance(v, dict) and v['id'] == 'fabricloader')
        extras = [fabric_metadata(entry(jar, item, 8 * 1024**2))['version']
                  for item in header.get('jars', []) if 'mixinextras' in item.lower()]
        return {'id': header['id'], 'version': header['version'], 'fabric': provided, 'mixinextras': extras}


class Catalogs:
    def __init__(self, directory, offline=False, catalog=None):
        self.directory = Path(directory)
        self.directory.mkdir(parents=True, exist_ok=True)
        self.offline = offline
        self.sources = {}
        self.targets = {t['id']: t for t in (catalog or load_catalog())['targets']}

    @cache
    def read(self, url):
        path = self.directory / hashlib.sha256(url.encode()).hexdigest()
        if self.offline:
            if not path.is_file():
                raise ValueError('Missing offline catalog for ' + url)
            data = path.read_bytes()
        else:
            data = download(url)
            path.write_bytes(data)
        self.sources[url] = hashlib.sha256(data).hexdigest()
        return data

    @cache
    def maven(self, name):
        document = fromstring(self.read(MAVEN[name] + '/maven-metadata.xml'), forbid_dtd=True)
        return {item.text for item in document.findall('versioning/versions/version')}

    @cache
    def modrinth(self, project):
        return json.loads(self.read(MODRINTH + project + '/version'))

    def fabric_loaders(self, target):
        if target['loader'] == 'quilt':
            return {q['fabric'] for q in self.quilt().values()}
        host = 'legacyfabric.net' if target['loader'] == 'legacy-fabric' else 'fabricmc.net'
        records = json.loads(self.read('https://meta.' + host + '/v2/versions/loader'))
        return {v['version'] for v in records if STABLE.fullmatch(v['version'])}

    def fabric_apis(self, target):
        mc = target['minecraft']
        owner = self.targets[target['artifactOf']] if 'artifactOf' in target else target
        suffixes = {mc, owner['minecraft'], *owner.get('compatibleMinecraft', []),
                    target['dependencies'].get('fabricApi', mc).split('+')[-1]}
        releases = {v for v in self.maven('fabric-api') if v.split('+')[-1] in suffixes}
        releases.update(row['version_number'] for row in self.modrinth('P7dR8mSH') if mc in row['game_versions'])
        return {v for v in releases if STABLE.fullmatch(v)}

    def unimixins(self, mc):
        releases = json.loads(self.read('https://api.github.com/repos/LegacyModdingMC/UniMixins/releases?per_page=100'))
        return {row['tag_name'] for row in releases if not row['draft'] and not row['prerelease']
                and any(a['name'] == f"+unimixins-all-{mc}-{row['tag_name']}.jar" for a in row['assets'])}

    def versions(self, target, dependency):
        if dependency == 'minecraft':
            data = json.loads(self.read('https://piston-meta.mojang.com/mc/game/version_manifest_v2.json'))
            return {row['id'] for row in data['versions'] if row['type'] == 'release' and STABLE.fullmatch(row['id'])}
        if dependency == 'java':
            releases = json.loads(self.read('https://api.adoptium.net/v3/info/available_releases'))
            return {str(i) for i in range(8, releases['most_recent_feature_release'] + 1)}
        if dependency == 'fabricloader':
            return self.fabric_loaders(target)
        if dependency in ('fabric', 'fabric-api'):
            return self.fabric_apis(target)
        if dependency == 'unimixins':
            return self.unimixins(target['minecraft'])
        return self.maven_versions(target, dependency)

    def maven_versions(self, target, dependency):
        mc = target['minecraft']
        deps = target['dependencies']
        if dependency == RESOURCE_LOADER:
            return {v for v in self.maven(dependency) if v.endswith('+' + mc) and STABLE.fullmatch(v)}
        if dependency in ('forge', 'early-neoforge'):
            return {v.split('-')[1] for v in self.maven(dependency)
                    if v.startswith(mc + '-') and STABLE.fullmatch(v.split('-')[1])}
        if dependency == 'neoforge':
            prefix = deps['loader'].rsplit('.', 1)[0] + '.'
            return {v for v in self.maven(dependency) if v.startswith(prefix) and re.fullmatch(r'[\d.]+(-beta)?', v)}
        if dependency == 'language-loader' and target['loader'] == 'forge':
            # Forge publishes JavaFML with Forge's version. Early NeoForge uses the same ID.
            releases = self.maven_versions(target, 'forge')
            if 'earlyNeoForge' in deps:
                releases |= self.maven_versions(target, 'early-neoforge')
            return releases
        if dependency in ('mixinbooter', 'language-loader', 'mixinextras', 'mixinextras-forge'):
            return {v for v in self.maven(dependency) if STABLE.fullmatch(v)}
        raise ValueError('No version source for required dependency ' + dependency)

    def inspect(self, url, expected, parse):
        if not re.fullmatch('[a-f0-9]{128}', expected):
            raise ValueError('Invalid SHA-512 for ' + url)
        # Cache only the small manifest, keyed by the immutable upstream JAR digest.
        path = self.directory / (expected + '.json')
        if not path.exists():
            if self.offline:
                raise ValueError('Missing offline JAR metadata for ' + url)
            payload = download(url)
            if hashlib.sha512(payload).hexdigest() != expected:
                raise ValueError('Checksum mismatch for ' + url)
            path.write_text(json.dumps(parse(payload)), encoding='utf-8')
        self.sources[url] = expected
        return json.loads(path.read_bytes())

    @cache
    def quilt(self):
        versions = json.loads(self.read('https://meta.quiltmc.org/v3/versions/loader'))
        result = {}
        for row in versions:
            v = row['version']
            if not STABLE.fullmatch(v):
                continue
            url = QUILT + f'{v}/quilt-loader-{v}.jar'
            mod = self.inspect(url, row['hashes']['sha512'], quilt_metadata)
            if mod['id'] != 'quilt_loader' or mod['version'] != v:
                raise ValueError('Unexpected Quilt Loader for ' + v)
            result[v] = mod
        return result

    @cache
    def fabric(self, name, version):
        if not STABLE.fullmatch(version):
            raise ValueError('Unexpected Fabric coordinate ' + version)
        if name == 'fabric-api':
            for record in self.modrinth('P7dR8mSH'):
                if record['version_number'] == version:
                    files = record['files']
                    primary, = files if len(files) == 1 else [f for f in files if f['primary']]
                    url = primary['url'].replace('https://cdn.modrinth.com//data/', 'https://cdn.modrinth.com/data/')
                    if not url.startswith('https://cdn.modrinth.com/data/P7dR8mSH/'):
                        raise ValueError('Unexpected Fabric API origin')
                    return self.inspect(url, primary['hashes']['sha512'], fabric_metadata)
        base = FABRIC + 'fabric-loader' if name == 'fabric-loader' else MAVEN[name]
        url = f'{base}/{version}/{name}-{version}.jar'
        checksum = self.read(url + '.sha512').decode().split()[0]
        return self.inspect(url, checksum, fabric_metadata)
