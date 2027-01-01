package cbbg.gradle

class TargetCatalog {
    private static final String FABRIC = 'fabric'

    final Map data
    private static final Set OPTIONAL_DEPENDENCIES = [
            'modMenu', 'clothConfig', 'yacl', 'sodium', 'iris', 'sulkan', 'renderScale',
            'chatPatches', 'immediatelyFast', 'threatenGl', 'forceGl3', 'forceGl2', 'satin'
    ] as Set

    static Map effectiveDependencies(Map target, String profile) {
        Map effective = new LinkedHashMap(target.dependencies)
        effective.putAll(target.compatibilityDependencyOverrides?.get(profile) ?: [:])
        effective
    }

    static String shaderImport(Map target) {
        target.renderer == 'renderpearl' ? '#include' : '#moj_import'
    }

    static boolean usesRenderSubpasses(Map target) {
        target.renderer == 'renderpearl' &&
                (target.minecraft == '26.4' || target.minecraft.startsWith('26.4.') ||
                        target.minecraft.startsWith('26.4-'))
    }

    static String renderPearlPipelineSources(Map target) {
        usesRenderSubpasses(target) ? 'renderpearl-subpass' : 'renderpearl-single-pass'
    }

    static TargetCatalog read(File file) {
        Object parsed = CandidateFiles.read(file)
        if (!(parsed instanceof Map)) {
            throw new IllegalArgumentException('Target catalog must be a JSON object')
        }
        new TargetCatalog((Map) parsed)
    }

    TargetCatalog(Map data) {
        if (!(data.schema instanceof Integer) || data.schema != 1) {
            throw new IllegalArgumentException('Unsupported target catalog schema')
        }
        if (!(data.targets instanceof List) || data.targets.isEmpty()) {
            throw new IllegalArgumentException('Target catalog must not be empty')
        }
        Set ids = [] as Set
        for (Object entry : data.targets) {
            if (!(entry instanceof Map)) {
                throw new IllegalArgumentException('Target must be an object')
            }
            Map target = (Map) entry
            String id = target.id instanceof String ? target.id : null
            if (!id) {
                throw new IllegalArgumentException('Target ID must be nonempty')
            }
            if (!ids.add(id)) {
                throw new IllegalArgumentException('Duplicate target: ' + id)
            }
            if (!(target.loader in [FABRIC, 'legacy-fabric', 'forge', 'neoforge', 'quilt'])) {
                throw new IllegalArgumentException('Unknown loader: ' + id)
            }
            if (!(target.minecraft instanceof String) || id != "${target.minecraft}-${target.loader}") {
                throw new IllegalArgumentException('Inconsistent target ID: ' + id)
            }
            if (!(target.java instanceof Integer) || !(target.java in [8, 17, 21, 25])) {
                throw new IllegalArgumentException('Unsupported Java version: ' + id)
            }
            if (target.containsKey('buildJava') &&
                    (!(target.buildJava instanceof Integer) || !(target.buildJava in [8, 17, 21, 25]))) {
                throw new IllegalArgumentException('Unsupported build Java version: ' + id)
            }
            if (!(target.implemented instanceof Boolean)) {
                throw new IllegalArgumentException('Missing implementation status: ' + id)
            }
            if (!(target.renderer instanceof String) || !target.renderer) {
                throw new IllegalArgumentException('Missing renderer: ' + id)
            }
            if (target.renderer == 'classic-gl' && !(target.projectionApi in ['joml', 'mojang-math'])) {
                throw new IllegalArgumentException('Missing or unsupported classic projection API: ' + id)
            }
            if (target.buildProfile != null && !safeProfile(target.buildProfile)) {
                throw new IllegalArgumentException('Invalid build profile: ' + id)
            }
            if (target.containsKey('fabricApiId') &&
                    (target.buildProfile != 'fabric-classic' || !(target.fabricApiId in [FABRIC, 'fabric-api']))) {
                throw new IllegalArgumentException('Invalid Fabric API ID: ' + id)
            }
            if (target.containsKey('versionIncludesLoader') && !(target.versionIncludesLoader instanceof Boolean)) {
                throw new IllegalArgumentException('Invalid package version format: ' + id)
            }
            if (target.buildProfile in ['fabric-classic', 'forge-classic'] &&
                    (!(target.sourceGroups instanceof List) || target.sourceGroups.isEmpty())) {
                throw new IllegalArgumentException('Classic build requires source groups: ' + id)
            }
            if (target.containsKey('sourceGroups') &&
                    (!(target.sourceGroups instanceof List) || target.sourceGroups.isEmpty() ||
                    target.sourceGroups.any { !safeSourcePath(it) })) {
                throw new IllegalArgumentException('Invalid source groups: ' + id)
            }
            List backends = target.backends instanceof List ? target.backends : []
            if (backends.isEmpty() || backends.any { !(it in ['opengl', 'vulkan']) } ||
                    backends.size() != backends.toSet().size()) {
                throw new IllegalArgumentException('Invalid backends: ' + id)
            }
            if (backends.contains('vulkan') && !(target.renderer in ['blaze-gpu-format', 'renderpearl'])) {
                throw new IllegalArgumentException('Renderer does not support Vulkan: ' + id)
            }
            if (target.compatibilityProfiles != null) {
                Map profiles = target.compatibilityProfiles instanceof Map ? target.compatibilityProfiles : [:]
                if (!profiles.containsKey('none')) {
                    throw new IllegalArgumentException('Compatibility profiles require a base fixture: ' + id)
                }
                for (Object item : profiles.entrySet()) {
                    Map.Entry profile = (Map.Entry) item
                    Object supported = profile.value
                    List available = backends
                    if (profile.key == 'vulkanmod') {
                        if (target.buildProfile != 'fabric-classic' || !target.dependencies?.vulkanMod ||
                                !(target.dependencies?.vulkanModSha512 ==~ /[0-9a-f]{128}/)) {
                            throw new IllegalArgumentException('VulkanMod compatibility requires a pinned classic Fabric adapter: ' + id)
                        }
                        available = ['vulkan']
                    }
                    if (!(profile.key instanceof String) || !profile.key ||
                            !(supported instanceof List) || supported.isEmpty() ||
                            supported.any { !(it instanceof String) || !available.contains(it) } ||
                            supported.size() != supported.toSet().size()) {
                        throw new IllegalArgumentException('Invalid compatibility backends: ' + id)
                    }
                }
                if (profiles.none.toSet() != backends.toSet()) {
                    throw new IllegalArgumentException('Base fixture must cover every backend: ' + id)
                }
            }
            if (target.containsKey('compatibilityDependencyOverrides')) {
                Map overrides = target.compatibilityDependencyOverrides instanceof Map ?
                        target.compatibilityDependencyOverrides : [:]
                if (overrides.isEmpty() || overrides.any { profile, pins ->
                    !(profile instanceof String) || !target.compatibilityProfiles?.containsKey(profile) ||
                            !(pins instanceof Map) || pins.isEmpty() || pins.any { name, pin ->
                        !(name instanceof String) || !OPTIONAL_DEPENDENCIES.contains(name) ||
                                !target.dependencies?.containsKey(name) ||
                                !(pin instanceof String) || !pin.trim()
                    }
                }) {
                    throw new IllegalArgumentException('Invalid compatibility dependency overrides: ' + id)
                }
            }
        }
        Map byId = data.targets.collectEntries { [(it.id): it] }
        for (Map owner : data.targets.findAll {
            it.containsKey('compatibleMinecraft') || it.containsKey('minecraftDependency')
        }) {
            if (!owner.containsKey('compatibleMinecraft')) {
                def preview = owner.minecraft =~ /^([0-9]+\.[0-9]+)-(snapshot|pre)-([0-9]+)$/
                boolean exactPreview = !owner.implemented && preview.matches() &&
                        owner.minecraftDependency == "${preview[0][1]}-${preview[0][2] == 'snapshot' ? 'alpha' : 'pre'}.${preview[0][3]}"
                boolean minorRange = owner.minecraft ==~ /[0-9]+\.[0-9]+/
                if (owner.loader != FABRIC || owner.artifactOf != null ||
                        !(exactPreview || (minorRange && owner.minecraftDependency == '~' + owner.minecraft))) {
                    throw new IllegalArgumentException('Invalid Minecraft dependency: ' + owner.id)
                }
                continue
            }
            List versions = owner.compatibleMinecraft instanceof List ? owner.compatibleMinecraft : []
            List<String> base = owner.minecraft.tokenize('.')
            String dependency = owner.loader == FABRIC && base.size() == 2 && base.every { it ==~ /[0-9]+/ } ?
                    ">=${owner.minecraft} <${base[0]}.${base[1].toInteger() + 1}" : null
            boolean forgeFamily = owner.loader in ['forge', 'neoforge'] &&
                    owner.buildProfile == owner.loader + '-modern'
            if ((!forgeFamily && owner.loader != FABRIC) || owner.artifactOf != null || versions.isEmpty() ||
                    owner.minecraftDependency != dependency ||
                    versions.size() != versions.toSet().size() ||
                    versions.any { !(it instanceof String) ||
                            !(it ==~ /${java.util.regex.Pattern.quote(owner.minecraft)}\.[0-9]+/) }) {
                throw new IllegalArgumentException('Invalid compatible Minecraft versions: ' + owner.id)
            }
            if (forgeFamily && versions.any { version ->
                Map runtime = byId[version + '-' + owner.loader]
                runtime?.artifactOf != owner.id || (owner.implemented && !runtime.implemented)
            }) {
                throw new IllegalArgumentException('Missing shared patch runtime: ' + owner.id)
            }
        }
        for (Map target : data.targets) {
            if (target.artifactOf == null) {
                continue
            }
            Map owner = target.artifactOf instanceof String ? byId[target.artifactOf] : null
            boolean sameMinecraft = owner != null && owner.minecraft == target.minecraft
            boolean compatiblePatch = owner != null && owner.compatibleMinecraft instanceof List &&
                    owner.compatibleMinecraft.contains(target.minecraft) && owner.java == target.java
            boolean quiltAlias = owner?.loader == FABRIC && target.loader == 'quilt' && (sameMinecraft || compatiblePatch)
            boolean patchAlias = compatiblePatch && target.loader == owner.loader &&
                    target.buildProfile == owner.buildProfile
            if (owner == null || owner.is(target) || owner.artifactOf != null ||
                    !(quiltAlias || patchAlias) ||
                    owner.java > target.java ||
                    owner.renderer != target.renderer || owner.projectionApi != target.projectionApi ||
                    owner.backends.toSet() != target.backends.toSet()) {
                throw new IllegalArgumentException('Invalid shared artifact reference: ' + target.id)
            }
            if (target.implemented && !owner.implemented) {
                throw new IllegalArgumentException('Shared artifact owner is not implemented: ' + target.id)
            }
        }
        if (data.containsKey('ciTargets')) {
            Object selected = data.ciTargets
            if (!(selected instanceof List) || selected.isEmpty() ||
                    selected.any { !(it instanceof String) || !ids.contains(it) } ||
                    selected.size() != selected.toSet().size()) {
                throw new IllegalArgumentException('CI targets must be known, unique target IDs')
            }
        }
        this.data = data
    }

    private static boolean safeProfile(Object value) {
        value instanceof String && value ==~ /[A-Za-z0-9][A-Za-z0-9-]*/
    }

    private static boolean safeSourcePath(Object value) {
        if (!(value instanceof String) || !value || value.contains('\\')) {
            return false
        }
        String path = (String) value
        if (path.startsWith('/') || path ==~ /^[A-Za-z]:.*/) {
            return false
        }
        List<String> parts = []
        for (String part : path.split('/')) {
            if (part == '..') {
                if (parts.isEmpty()) {
                    return false
                }
                parts.remove(parts.size() - 1)
            } else if (part && part != '.') {
                parts.add(part)
            }
        }
        !parts.isEmpty()
    }

    List<Map> select(String selection = null, boolean requireImplemented = false) {
        List<Map> targets = (List<Map>) data.targets
        if (selection != null) {
            List<String> requested = selection.split(',', -1).toList()
            if (requested.any { !it } || requested.size() != requested.toSet().size()) {
                throw new IllegalArgumentException('Selection must contain unique, nonempty target IDs')
            }
            Set unknown = requested.toSet() - targets.collect { it.id }.toSet()
            if (!unknown.isEmpty()) {
                throw new IllegalArgumentException('Unknown targets: ' + unknown.sort().join(', ') +
                        '. Use target IDs from targets.json. Available targets: ' + targets.collect { it.id }.join(', '))
            }
            targets = targets.findAll { requested.contains(it.id) }
        }
        if (requireImplemented) {
            List pending = targets.findAll { !it.implemented }.collect { it.id }
            if (!pending.isEmpty()) {
                throw new IllegalArgumentException('Targets not implemented: ' + pending.join(', ') +
                        '. Select a completed target; release candidates require implemented=true in targets.json. Implemented targets: ' +
                        data.targets.findAll { it.implemented }.collect { it.id }.join(', '))
            }
        }
        targets
    }

    List<Map> selectProfile(String profile, boolean requireImplemented = false) {
        List<String> ids = data.targets.findAll { it.buildProfile == profile }.collect { it.id }
        if (ids.isEmpty()) {
            throw new IllegalArgumentException('Unknown or empty build profile: ' + profile)
        }
        select(ids.join(','), requireImplemented)
    }

    List<Map> artifacts(String selection = null, boolean requireImplemented = false) {
        Map byId = data.targets.collectEntries { [(it.id): it] }
        List<Map> owners = []
        Set seen = [] as Set
        for (Map target : select(selection, requireImplemented)) {
            Map owner = byId[target.artifactOf ?: target.id]
            if (requireImplemented && !owner.implemented) {
                throw new IllegalArgumentException('Artifact owner not implemented: ' + owner.id)
            }
            if (seen.add(owner.id)) {
                owners.add(owner)
            }
        }
        owners
    }

    List<Map> matrix(String selection = null, boolean requireImplemented = false) {
        List<Map> runtimes = select(selection, requireImplemented)
        artifacts(selection, requireImplemented).collect { Map owner ->
            if (!owner.buildProfile) {
                throw new IllegalArgumentException('No build profile configured for ' + owner.id)
            }
            Map row = owner.subMap(['id', 'minecraft', 'loader', 'java', 'renderer', 'buildProfile'])
            row.runtimeTargets = runtimes.findAll { (it.artifactOf ?: it.id) == owner.id }.collect { it.id }
            row
        }
    }

    List<Map> defaults(boolean requireImplemented = false) {
        if (!data.ciTargets) {
            throw new IllegalArgumentException('No CI targets configured')
        }
        select(data.ciTargets.join(','), requireImplemented)
    }

    Map<String, Map> releaseTargets(List<String> selection) {
        if (!selection || selection.any { !(it instanceof String) || !it } ||
                selection.size() != selection.toSet().size()) {
            throw new IllegalArgumentException('Invalid explicit target selection')
        }
        def selected = select(selection.join(','))
        data.targets.findAll { it.artifactOf }.each { target ->
            if ((selection.contains(target.id) && !selection.contains(target.artifactOf)) ||
                    (selection.contains(target.artifactOf) && target.implemented && !selection.contains(target.id))) {
                throw new IllegalArgumentException('Selection omits a shared-artifact runtime: ' + target.id +
                        '. Include its owner and all implemented aliases with -Ptargets=' +
                        data.targets.findAll { it.id == (target.artifactOf ?: target.id) ||
                                (it.artifactOf == (target.artifactOf ?: target.id) && it.implemented) }.collect { it.id }.join(','))
            }
        }
        selected.collectEntries { [(it.id): it] }
    }
}
