package cbbg.gradle

import org.gradle.api.GradleException
import java.util.regex.Pattern

class ChangelogNotes {
    private static final String MISSING_TARGETS_MESSAGE = 'Release notes require selected targets'
    private static final String COMPATIBILITY = '#### Unofficial compatibility'
    private static final String CONTRIBUTORS = '### Contributors'
    private static final String SPONSORS = '### Sponsors'
    private static final String QUILT = 'quilt'
    private static final String FABRIC = 'fabric'
    private static final String NEOFORGE = 'neoforge'

    static String select(File changelog, String version, Map target) {
        select(changelog, version, [target])
    }

    static String select(File changelog, String version, List<Map> targets) {
        if (!targets) {
            throw new GradleException(MISSING_TARGETS_MESSAGE)
        }
        List<String> lines = changelog.readLines('UTF-8')
        List<Integer> levels = headingLevels(lines)
        List<Integer> headings = (0..<lines.size()).findAll { levels[it] == 2 }
        Set<Integer> selected = []
        targets.each { target ->
            Map owner = target.artifactOf ? targets.find { it.id == target.artifactOf } : null
            Map identity = owner && (target.loader == FABRIC ||
                    (target.loader == QUILT && target.minecraft != owner.minecraft)) ? owner : target
            String identifier = version + '-mc' + identity.minecraft + '-' + identity.loader
            List<Integer> matches = headings.findAll { identifiers(lines[it]).contains(identifier) }
            if (matches.isEmpty()) {
                matches = headings.findAll {
                    !lines[it].contains('<!--') &&
                            lines[it] ==~ /## \[${Pattern.quote(version)}\](?:\s+-\s+\d{4}-\d{2}-\d{2})?\s*/
                }
            }
            if (matches.size() != 1) { throw new GradleException('Expected one changelog entry for ' + identifier +
                    ' in ' + changelog + '; found ' + matches.size() +
                    '. Use one H2 release heading with <!-- [' + identifier + '] -->, or one shared ## [' + version + '] heading.') }
            selected.add(matches.first())
        }
        if (selected.size() != 1) {
            throw new GradleException('Selected targets must share one changelog entry')
        }
        int start = selected.first() + 1
        int end = headings.find { it >= start } ?: lines.size()
        forTargets(lines.subList(start, end).join('\n'), targets)
    }

    static String forTargets(String notes, List<Map> targets) {
        if (!targets) {
            throw new GradleException(MISSING_TARGETS_MESSAGE)
        }
        List<String> lines = notes.readLines()
        List<Integer> levels = headingLevels(lines)
        List<String> filtered = []
        boolean include = true
        boolean contributors = false
        for (int i = 0; i < lines.size(); i++) {
            if (levels[i] in [1, 2, 3]) {
                include = true
                contributors = levels[i] == 3 && lines[i] == CONTRIBUTORS
            }
            if (levels[i] == 4 && lines[i] == COMPATIBILITY) {
                int start = i
                while (i + 1 < lines.size() && levels[i + 1] == 0) i++
                filtered.addAll(compatibilityTable(lines.subList(start, i + 1), targets))
                continue
            }
            if (contributors && include && lines[i].startsWith('- ')) {
                int start = i
                List<String> contributions = []
                while (i + 1 < lines.size() && lines[i + 1].startsWith('  - **')) {
                    String item = lines[++i]
                    def label = item =~ /^  - \*\*(.+?)\*\* — .+$/
                    if (!label.matches()) throw new GradleException('Invalid contributor scope: ' + item)
                    Map appliesTo = scope(label.group(1))
                    if (targets.any { applies(appliesTo, it) }) contributions.add(item)
                }
                if (start == i || contributions) {
                    filtered.add(lines[start])
                    filtered.addAll(contributions)
                }
                continue
            }
            if (levels[i] == 4) {
                Map scope = scope(lines[i].substring(5).replaceFirst(/\s+#+\s*$/, '').trim())
                include = targets.any { applies(scope, it) }
            }
            if (include) {
                filtered.add(lines[i])
            }
        }
        List<Integer> filteredLevels = headingLevels(filtered)
        List<String> result = []
        int i = 0
        while (i < filtered.size()) {
            int level = filteredLevels[i]
            if (level in [3, 4]) {
                int end = (i + 1..<filtered.size()).find {
                    filteredLevels[it] > 0 && filteredLevels[it] <= level
                } ?: filtered.size()
                if (!hasContent(filtered, filteredLevels, i + 1, end)) { i = end; continue }
            }
            result.add(filtered[i++])
        }
        if (!hasContent(result, headingLevels(result), 0, result.size())) {
            throw new GradleException('Changelog entry is empty for the selected targets')
        }
        result.join('\n').trim() + '\n'
    }

    static String forPublication(String notes, List<Map> targets) {
        if (!targets) {
            throw new GradleException(MISSING_TARGETS_MESSAGE)
        }
        Map<String, List<Map>> versions = targets.groupBy { it.minecraft }
        String publicNotes = notes.replaceFirst(/\s*<!-- cbbg-candidate-run: [1-9][0-9]* -->\s*$/, '')
        // Credits belong to the download as a whole, even if it covers several game versions.
        List<String> changes = []
        List<String> credits = []
        boolean inCredits = false
        List<String> selected = forTargets(publicNotes, targets).readLines()
        List<Integer> headings = headingLevels(selected)
        for (int i = 0; i < selected.size(); i++) {
            if (headings[i] in [1, 2, 3]) {
                inCredits = headings[i] == 3 && selected[i] in [CONTRIBUTORS, SPONSORS]
            }
            (inCredits ? credits : changes).add(selected[i])
        }
        String bodyNotes = changes.join('\n')
        List<String> sections = versions.collect { minecraft, runtimes ->
            List<String> lines = forTargets(bodyNotes, runtimes).readLines()
            List<Integer> levels = headingLevels(lines)
            List<String> result = []
            boolean removedHeading = false
            for (int i = 0; i < lines.size(); i++) {
                String line = lines[i]
                if (levels[i] == 4 && line != COMPATIBILITY) {
                    Map scope = scope(line.substring(5).replaceFirst(/\s+#+\s*$/, '').trim())
                    if (runtimes.every { applies(scope, it) }) {
                        removedHeading = true
                        continue
                    }
                    line = '#### Minecraft ' + minecraft + ' — ' + scope.loaderLabel
                }
                if (removedHeading && !line.trim()) {
                    continue
                }
                removedHeading = false
                result.add(line)
            }
            String body = result.join('\n').trim()
            versions.size() == 1 ? body : '## Minecraft ' + minecraft + '\n\n' + body
        }
        if (credits) sections.add(credits.join('\n').trim())
        sections.join('\n\n') + '\n'
    }

    private static List<String> compatibilityTable(List<String> section, List<Map> targets) {
        int header = section.findIndexOf { it.startsWith('|') }
        if (header < 0 || header + 2 >= section.size()) {
            throw new GradleException('Expected an unofficial compatibility table')
        }
        List<String> rows = []
        for (String row : section.drop(header + 2)) {
            if (row.isBlank()) continue
            def cells = row =~ /^\| [0-9.]+(?:(?:<br>|, )[0-9.]+)* \| ([^|]+) \| ([0-9.]+) (?:Fabric|Forge) \| .+\|$/
            if (!cells.matches()) throw new GradleException('Invalid compatibility row: ' + row)
            String minecraft = cells.group(2)
            List<String> loaders = cells.group(1).split(' and ').findAll { label ->
                String loader = label.tokenize().first().toLowerCase(Locale.ROOT)
                targets.any { it.minecraft == minecraft && it.loader == loader }
            }
            if (loaders) rows.add(row.substring(0, cells.start(1)) + loaders.join(' and ') + row.substring(cells.end(1)))
        }
        rows ? section.take(header + 2) + rows + [''] : []
    }

    private static boolean applies(Map scope, Map target) {
        (!scope.minecraft || scope.minecraft.contains(target.minecraft)) &&
                (!scope.loader || scope.loader == target.loader ||
                        (scope.loader == NEOFORGE && target.dependencies?.earlyNeoForge))
    }

    private static boolean hasContent(List<String> lines, List<Integer> levels, int start, int end) {
        (start..<end).any { levels[it] == 0 && lines[it].trim() && !(lines[it].trim() ==~ /<!--.*-->/) }
    }

    private static Map scope(String title) {
        Map loaders = [(FABRIC): FABRIC, (QUILT): QUILT, 'forge': 'forge',
                       (NEOFORGE): NEOFORGE, 'legacy fabric': 'legacy-fabric']
        def version = title =~ /(?i)^Minecraft ([0-9][0-9A-Za-z._-]*(?:,\s*[0-9][0-9A-Za-z._-]*)*)(?:\s+[—–-]\s+(.+))?$/
        if (version.matches()) {
            String label = version[0][2]
            String loader = label == null ? null : loaders[label.toLowerCase(Locale.ROOT)]
            if (label != null && loader == null) {
                throw new GradleException('Unknown changelog loader: ' + label)
            }
            return [minecraft: version[0][1].split(/,\s*/).toList(), loader: loader, loaderLabel: label]
        }
        String loader = loaders[title.toLowerCase(Locale.ROOT)]
        if (loader == null) {
            throw new GradleException('Expected a Minecraft version or loader scope: ' + title)
        }
        [loader: loader, loaderLabel: title]
    }

    private static List<String> identifiers(String heading) {
        def comment = heading =~ /<!--(.*?)-->\s*$/
        if (!comment.find()) {
            return []
        }
        (comment.group(1) =~ /\[([^\]]+)\]/).collect { it[1] }
    }

    private static List<Integer> headingLevels(List<String> lines) {
        String fence = null
        List<Integer> levels = []
        lines.each { line ->
            def marker = line =~ /^ {0,3}(`{3,}|~{3,})(.*)$/
            if (fence != null) {
                if (marker.matches() && marker[0][1][0] == fence[0] &&
                        marker[0][1].length() >= fence.length() && !marker[0][2].trim()) {
                    fence = null
                }
                levels.add(0)
            } else if (marker.matches()) {
                fence = marker[0][1]
                levels.add(0)
            } else {
                def heading = line =~ /^(#{1,6})\s+.+$/
                levels.add(heading.matches() ? heading[0][1].length() : 0)
            }
        }
        levels
    }
}
