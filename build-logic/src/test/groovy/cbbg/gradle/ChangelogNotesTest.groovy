package cbbg.gradle

import org.gradle.api.GradleException
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import static org.junit.jupiter.api.Assertions.*

class ChangelogNotesTest {
    @TempDir File directory
    Map target = [minecraft: '26.3', loader: 'fabric']

    @Test void platformNotesPreserveExamplesAndRemoveReleaseMetadata() {
        String body = '''### Added

- Example:

```markdown
#### Minecraft 1.21.1
<!-- cbbg-candidate-run: 123 -->
```
'''
        assertEquals(body, ChangelogNotes.forPublication(
                body + '\n<!-- cbbg-candidate-run: 456 -->\n', [target]))
        assertThrows(GradleException) { ChangelogNotes.forPublication(body, []) }
    }

    private File changelog(String content) {
        File file = new File(directory, 'CHANGELOG.md')
        file.setText(content, 'UTF-8')
        file
    }

    @Test void selectsTheTargetIdentifierAndExcludesOtherReleases() {
        File file = changelog('''# Changelog
## [Unreleased]
## [1.4.1 for Minecraft 26.3 NeoForge] - 2026-09-27 <!-- [1.4.1-mc26.3-neoforge] -->
Other loader.
## [1.4.1 for Minecraft 26.3 Fabric] - 2026-09-27 <!-- [1.4.1-mc26.3-fabric] -->

### Added

- Minecraft 26.3 support.

## [1.4.0] - 2026-09-22
Previous release.
''')
        assertEquals('### Added\n\n- Minecraft 26.3 support.\n', ChangelogNotes.select(file, '1.4.1', target))
    }

    @Test void theVisibleTitleCanChangeWithoutChangingSelection() {
        assertEquals('Notes.\n', ChangelogNotes.select(changelog(
                '## [A readable title] - 2026-09-27 <!-- [1.4.1-mc26.3-fabric] -->\nNotes.\n'), '1.4.1', target))
    }

    @Test void patchAliasesUseTheArtifactOwnersChangelogEntry() {
        File file = changelog('## [Release] <!-- [1.4.1-mc26.1-fabric] -->\n#### Minecraft 26.1.2 — Fabric\n- Patch fix.\n')
        List<Map> targets = [[id: '26.1-fabric', minecraft: '26.1', loader: 'fabric'],
                             [id: '26.1.2-fabric', minecraft: '26.1.2', loader: 'fabric', artifactOf: '26.1-fabric']]
        assertEquals('#### Minecraft 26.1.2 — Fabric\n- Patch fix.\n',
                ChangelogNotes.select(file, '1.4.1', targets))
    }

    @Test void supportsHistoricalVersionHeadings() {
        assertEquals('Historical notes.\n', ChangelogNotes.select(changelog(
                '## [1.4.0] - 2026-09-22\nHistorical notes.\n'), '1.4.0', target))
    }

    @Test void crossVersionQuiltAliasesUseTheSelectedArtifactOwnersEntry() {
        File file = changelog('## [Release] <!-- [1.4.1-mc26.1-fabric] -->\n#### Minecraft 26.1.2 — Quilt\n- Quilt fix.\n')
        List<Map> targets = [[id: '26.1-fabric', minecraft: '26.1', loader: 'fabric'],
                             [id: '26.1.2-quilt', minecraft: '26.1.2', loader: 'quilt', artifactOf: '26.1-fabric']]
        assertEquals('#### Minecraft 26.1.2 — Quilt\n- Quilt fix.\n',
                ChangelogNotes.select(file, '1.4.1', targets))
    }

    @Test void sameVersionQuiltAliasesKeepTheirOwnEntryIdentifier() {
        File file = changelog('## [Release] <!-- [1.4.1-mc26.3-fabric] [1.4.1-mc26.3-quilt] -->\n- Shared fix.\n')
        List<Map> targets = [[id: '26.3-fabric', minecraft: '26.3', loader: 'fabric'],
                             [id: '26.3-quilt', minecraft: '26.3', loader: 'quilt', artifactOf: '26.3-fabric']]
        assertEquals('- Shared fix.\n', ChangelogNotes.select(file, '1.4.1', targets))
        assertThrows(GradleException) {
            ChangelogNotes.select(changelog('## [Release] <!-- [1.4.1-mc26.3-fabric] -->\n- Fabric fix.\n'),
                    '1.4.1', targets)
        }
    }

    @Test void rejectsMissingDuplicateAndEmptyEntries() {
        String heading = '## [Release] - 2026-09-27 <!-- [1.4.1-mc26.3-fabric] -->\n'
        for (String content : ['## [1.4.2]\nOther release.\n', heading,
                               heading + 'First.\n' + heading + 'Second.\n']) {
            assertThrows(GradleException) { ChangelogNotes.select(changelog(content), '1.4.1', target) }
        }
    }

    @Test void rejectsASectionForAnotherLoaderOrMinecraftVersion() {
        for (String identifier : ['1.4.1-mc26.3-quilt', '1.4.1-mc26.2-fabric']) {
            assertThrows(GradleException) {
                ChangelogNotes.select(changelog('## [Release] <!-- [' + identifier + '] -->\nNotes.\n'), '1.4.1', target)
            }
        }
    }

    @Test void selectsSharedAndApplicableChangesFromOneRelease() {
        File file = changelog('''## [1.5.0] - 2026-10-01 <!-- [1.5.0-mc26.3-fabric] [1.5.0-mc26.2-neoforge] -->
### Added

- Shared feature.

#### Minecraft 26.3

- Version feature.

#### Fabric

- Loader feature.

#### Minecraft 26.2 — NeoForge

- Other target feature.

### Fixed

#### NeoForge

- Other loader fix.
''')
        String notes = ChangelogNotes.select(file, '1.5.0', target)
        assertTrue(notes.contains('Shared feature.'))
        assertTrue(notes.contains('Version feature.'))
        assertTrue(notes.contains('Loader feature.'))
        assertFalse(notes.contains('Other target'))
        assertFalse(notes.contains('Other loader'))
        assertFalse(notes.contains('### Fixed'))
        String shared = ChangelogNotes.select(file, '1.5.0', [target, [minecraft: '26.2', loader: 'neoforge']])
        assertTrue(shared.contains('Other target feature.'))
        assertTrue(shared.contains('Other loader fix.'))
        assertEquals(1, shared.count('Shared feature.'))
    }

    @Test void doesNotUseASharedEntryForAnUnlistedTarget() {
        assertThrows(GradleException) {
            ChangelogNotes.select(changelog('''## [1.5.0] <!-- [1.5.0-mc26.2-fabric] -->
### Added
- Another target.
'''), '1.5.0', target)
        }
    }

    @Test void groupedVersionsSelectEachApplicableTargetOnce() {
        String body = '''### Fixed
- Shared fix.
#### Minecraft 1.21.1, 1.21.11
- Older-version fix.
#### Minecraft 1.21.11, 26.1, 26.1.1, 26.1.2, 26.2
- Overlapping fix.
#### Minecraft 26.2, 26.3 — Fabric
- Fabric fix.
'''
        List<Map> cases = [
                [minecraft: '1.21.1', loader: 'fabric', expected: ['Older-version fix.']],
                [minecraft: '1.21.11', loader: 'fabric', expected: ['Older-version fix.', 'Overlapping fix.']],
                [minecraft: '26.1', loader: 'fabric', expected: ['Overlapping fix.']],
                [minecraft: '26.1.1', loader: 'fabric', expected: ['Overlapping fix.']],
                [minecraft: '26.1.2', loader: 'fabric', expected: ['Overlapping fix.']],
                [minecraft: '26.2', loader: 'fabric', expected: ['Overlapping fix.', 'Fabric fix.']],
                [minecraft: '26.3', loader: 'fabric', expected: ['Fabric fix.']],
                [minecraft: '26.2', loader: 'neoforge', expected: ['Overlapping fix.']],
                [minecraft: '26.3', loader: 'neoforge', expected: []]
        ]
        cases.each { selected ->
            String notes = ChangelogNotes.forTargets(body, [selected])
            assertTrue(notes.contains('Shared fix.'), selected.toString())
            ['Older-version fix.', 'Overlapping fix.', 'Fabric fix.'].each { change ->
                assertEquals(selected.expected.contains(change), notes.contains(change), selected.toString())
            }
        }
        String shared = ChangelogNotes.forTargets(body, cases)
        ['Shared fix.', 'Older-version fix.', 'Overlapping fix.', 'Fabric fix.'].each { change ->
            assertEquals(1, shared.count(change))
        }
    }

    @Test void rejectsMalformedGroupedScopes() {
        for (String scope : ['Minecraft 26.2,', 'Minecraft 26.2,, 26.3',
                             'Minecraft 26.2, Fabric', 'Minecraft 26.2, 26.3 — Fabrci']) {
            assertThrows(GradleException) { ChangelogNotes.forTargets('#### ' + scope + '\n- Fix.\n', [target]) }
        }
    }

    @Test void platformNotesAreCompleteForEachMinecraftVersion() {
        String body = '''### Added
- Shared addition.
### Fixed
- Shared fix.
#### Minecraft 1.21.1, 1.21.11
- Older fix.
#### Minecraft 1.21.1, 1.21.11, 26.1, 26.1.1, 26.1.2, 26.2
- Transparency fix.
#### Minecraft 1.21.1, 26.2
- Precision fix.
<!-- cbbg-candidate-run: 123 -->
'''
        Map expected = [
                '1.21.1': ['Older fix.', 'Transparency fix.', 'Precision fix.'],
                '1.21.11': ['Older fix.', 'Transparency fix.'],
                '26.1': ['Transparency fix.'], '26.1.1': ['Transparency fix.'],
                '26.1.2': ['Transparency fix.'], '26.2': ['Transparency fix.', 'Precision fix.'],
                '26.3': []]
        expected.each { version, fixes ->
            String notes = ChangelogNotes.forPublication(body, [[minecraft: version, loader: 'fabric']])
            assertEquals(['- Shared addition.', '- Shared fix.'] + fixes.collect { '- ' + it },
                    notes.readLines().findAll { it.startsWith('- ') }, version)
            assertFalse(notes.contains('####'), version)
            assertFalse(notes.contains('cbbg-candidate-run'), version)
        }
        assertEquals(body.trim() + '\n', ChangelogNotes.forTargets(body,
                expected.keySet().collect { [minecraft: it, loader: 'fabric'] }))
    }

    @Test void contributorsAreGroupedOncePerDownloadWithOnlyApplicablePullRequests() {
        String body = '''### Fixed

- Common fix.

#### Minecraft 26.4.1

- Patch fix.

### Contributors

- [Example](https://example.org)
  - **Minecraft 26.3, 26.4, 26.4.1** — [Screenshot fix (#1)](https://github.com/example/mod/pull/1)
  - **Minecraft 26.4, 26.4.1** — [Cloud fix (#2)](https://github.com/example/mod/pull/2)
- Another contributor
  - **Minecraft 26.3 — Quilt** — [Quilt fix (#3)](https://github.com/example/mod/pull/3)
'''
        List targets = ['26.4', '26.4.1'].collect { [minecraft: it, loader: 'fabric'] }
        String notes = ChangelogNotes.forPublication(body, targets)
        assertEquals(1, notes.count('### Contributors'))
        assertEquals(1, notes.count('[Example]'))
        assertEquals(1, notes.count('Cloud fix'))
        assertFalse(notes.contains('Another contributor'))
        assertTrue(notes.indexOf('### Contributors') > notes.indexOf('Patch fix.'))
        assertEquals(2, notes.count('Common fix.'))
        assertEquals(notes, ChangelogNotes.forPublication(ChangelogNotes.forTargets(body, targets), targets))
        String single = ChangelogNotes.forPublication(body, [target])
        assertTrue(single.contains('Screenshot fix'))
        assertFalse(single.contains('Cloud fix'))
        assertFalse(single.contains('Quilt fix'))
        assertTrue(ChangelogNotes.forTargets(body, [[minecraft: '26.3', loader: 'quilt']]).contains('Quilt fix'))
        assertEquals('### Fixed\n\n- Common fix.\n',
                ChangelogNotes.forPublication(body, [[minecraft: '26.2', loader: 'fabric']]))
        assertThrows(GradleException) { ChangelogNotes.forTargets(body.replace('Quilt**', 'Quillt**'), [target]) }
    }

    @Test void sponsorsAppearOnceAfterContributorsAndEmptyCategoriesDisappear() {
        String body = '''### Added
### Changed
### Fixed
- Common fix.
### Deprecated
### Removed
### Notes
### Contributors
- Contributor
  - **Minecraft 26.3** — [Fix (#1)](https://github.com/example/mod/pull/1)
### Sponsors

- Example sponsor
'''
        List targets = [target, [minecraft: '26.4', loader: 'fabric']]
        String notes = ChangelogNotes.forPublication(body, targets)
        assertEquals(1, notes.count('### Sponsors'))
        assertTrue(notes.endsWith('### Sponsors\n\n- Example sponsor\n'))
        assertTrue(notes.indexOf('### Sponsors') > notes.indexOf('### Contributors'))
        assertEquals(['### Fixed', '### Fixed', '### Contributors', '### Sponsors'],
                notes.readLines().findAll { it.startsWith('### ') })
        String empty = body.replace('- Example sponsor', '<!-- List sponsors here -->')
        assertEquals('### Fixed\n- Common fix.\n',
                ChangelogNotes.forTargets(empty, [targets.last()]))
        assertEquals('### Fixed\n- Common fix.\n\n### Sponsors\n\n- Example sponsor\n',
                ChangelogNotes.forPublication(body, [targets.last()]))
    }

    @Test void unofficialCompatibilityKeepsOnlyMatchingDownloadsAndTheirInstructions() {
        String common = '### Fixed\n- Common fix.\n'
        String fabric = '''### Unofficial compatibility
- Fabric instructions
  - **Minecraft 1.20.1 — Fabric** — 1.20 and 1.20.2
'''
        String notes = common + fabric + '''  - **Minecraft 1.21.1 — Fabric** — 1.21
- Forge instructions
  - **Minecraft 1.20.1 — Forge** — 1.20 with Forge 46.0.14
'''
        List targets = ['fabric', 'quilt'].collect { [minecraft: '1.20.1', loader: it] }
        assertEquals(common + fabric, ChangelogNotes.forPublication(notes, targets))
        assertEquals(common, ChangelogNotes.forPublication(notes, [targets.last()]))
        String quilt = notes.replace('1.20.1 — Fabric', '1.20.1 — Quilt')
        assertEquals(common, ChangelogNotes.forPublication(quilt, [targets.first()]))
        assertEquals(common + fabric.replace('Fabric**', 'Quilt**'), ChangelogNotes.forPublication(quilt, targets))
        assertEquals(common, ChangelogNotes.forPublication(notes, [[minecraft: '1.20.1', loader: 'neoforge']]))
    }

    @Test void sharedCompatibilityNamesOnlyTheSelectedLoaders() {
        String notes = '''### Fixed
- Common fix.
### Unofficial compatibility
- Use a copy.
  - **Minecraft 1.20.1 — Fabric and Quilt** — 1.20 and 1.20.2
'''
        List targets = ['fabric', 'quilt'].collect { [minecraft: '1.20.1', loader: it] }
        assertEquals(notes, ChangelogNotes.forPublication(notes, targets))
        targets.each { target ->
            assertEquals(notes.replace('Fabric and Quilt', target.loader.capitalize()),
                    ChangelogNotes.forPublication(notes, [target]))
        }
        assertEquals('### Fixed\n- Common fix.\n',
                ChangelogNotes.forPublication(notes, [[minecraft: '1.20.1', loader: 'forge']]))
    }

    @Test void sharedArtifactsGiveEveryMinecraftVersionStandaloneNotes() {
        String notes = ChangelogNotes.forPublication('''### Added
- Common addition.
### Fixed
#### Minecraft 26.1, 26.1.1, 26.1.2
- Common fix.
#### Minecraft 26.1.2
- Patch fix.
''', ['26.1', '26.1.1', '26.1.2'].collect { [minecraft: it, loader: 'fabric'] })
        assertEquals('''## Minecraft 26.1

### Added
- Common addition.
### Fixed
- Common fix.

## Minecraft 26.1.1

### Added
- Common addition.
### Fixed
- Common fix.

## Minecraft 26.1.2

### Added
- Common addition.
### Fixed
- Common fix.
- Patch fix.
''', notes)
    }

    @Test void platformNotesKeepOnlyRelevantLoaderRestrictions() {
        String notes = ChangelogNotes.forPublication('''### Fixed
- Shared fix.
#### Minecraft 26.2, 26.3 — Fabric
- Fabric fix.
#### NeoForge
- Unrelated fix.
''', [[minecraft: '26.3', loader: 'fabric'], [minecraft: '26.3', loader: 'quilt']])
        assertEquals('''### Fixed
- Shared fix.
#### Minecraft 26.3 — Fabric
- Fabric fix.
''', notes)
    }

    @Test void requiresMultiTargetSelectionToReferToOneRelease() {
        assertThrows(GradleException) {
            ChangelogNotes.select(changelog('''## [Fabric] <!-- [1.5.0-mc26.3-fabric] -->
- Fabric change.
## [NeoForge] <!-- [1.5.0-mc26.3-neoforge] -->
- NeoForge change.
'''), '1.5.0', [target, [minecraft: '26.3', loader: 'neoforge']])
        }
    }

    @Test void ignoresHeadingsInsideCodeBlocks() {
        String body = '''### Fixed

- Shared fix.

```md
## [Another release]
#### Unknown heading
```

#### Minecraft 26.3 — FABRIC

- Target fix.
'''
        assertEquals(body, ChangelogNotes.select(changelog(
                '## [Release] <!-- [1.5.0-mc26.3-fabric] -->\n' + body), '1.5.0', target))
    }

    @Test void rejectsUnknownScopesAndEmptyApplicableNotes() {
        for (String body : ['#### Fabrci\n- Misspelled loader.\n',
                             '### Fixed\n#### NeoForge\n- Other loader.\n',
                             '### Fixed\n#### Fabric\n']) {
            assertThrows(GradleException) { ChangelogNotes.forTargets(body, [target]) }
        }
    }

    @Test void sharedArtifactNotesIncludeEachSelectedLoader() {
        String body = '''### Fixed
- Shared fix.
#### Fabric
- Fabric fix.
#### Quilt
- Quilt fix.
#### Forge
- Forge fix.
'''
        String result = ChangelogNotes.forTargets(body, [target, [minecraft: '26.3', loader: 'quilt']])
        assertTrue(result.contains('Fabric fix.'))
        assertTrue(result.contains('Quilt fix.'))
        assertFalse(result.contains('Forge fix.'))
    }

    @Test void recognizesLegacyFabricScope() {
        assertEquals('#### Legacy Fabric\n- Legacy fix.\n', ChangelogNotes.forTargets(
                '#### Legacy Fabric\n- Legacy fix.\n', [[minecraft: '1.7.10', loader: 'legacy-fabric']]))
    }
}
