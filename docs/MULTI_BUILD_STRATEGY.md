# Multi-Build Strategy for Version-Specific Bundles

## Problem Statement

Lucee removed the `ExecutionLog` interface in version 8.0, which breaks OSGi bundle deployments compiled against earlier versions. Additionally, the `PageSource` class moved between package locations across versions.

**Goal:** Support deployments on Lucee 5.3 through 8.0+ from a single codebase, with version-specific bundle jars for each major release group.

## Current Solution (Phase 1: Reflection-Based)

### Implementation
- **Compile target:** Lucee 8.0.0.310 (most restrictive version)
- **Approach:** Pure reflection for all Lucee APIs
- **Bundle variants:** Four reflective implementations, one for each version group

### Deployment Modes

#### 1. Agent Mode (Recommended) ⭐
```bash
java -javaagent:/path/to/lucee-coverage-agent.jar ...
```
- **Status:** ✅ **FULLY WORKING** on all Lucee versions (5.3-8.0+)
- **Mechanism:** Java instrumentation via `Hook` class with reflection
- **Test results:** 14/14 PASS on all Lucee versions
- **Advantages:**
  - Single build works everywhere
  - No OSGi configuration needed
  - Modern, standardized approach
  - No version-specific concerns
  - **RECOMMENDED DEPLOYMENT**

#### 2. Bundle Mode (OSGi Plugin)
```
Deploy: lucee-coverage-lucee{53,6x,7x}.jar to Lucee's lib/
Configure: lucee-config.json (copy to Lucee root)
```
- **Status for Lucee 5.3-7.x:** ⚠️ Untested (reflection-based code)
- **Status for Lucee 8+:** ❌ **NOT SUPPORTED** (architectural limitation)
- **Mechanism:** OSGi bundle registration via manifest
- **Known limitation:** Lucee 8 removed `ExecutionLog` interface that bundles depend on

### Why Multiple Bundles?

| Lucee Version | ExecutionLog | PageSource Location | Bundle Name |
|---------------|--------------|-------------------|-------------|
| 5.3-5.4       | ✅ Present   | `lucee.runtime.PageSource` | `lucee-coverage-lucee53.jar` |
| 6.0-6.2       | ✅ Present   | `lucee.runtime.PageSource` | `lucee-coverage-lucee6x.jar` |
| 7.0-7.4       | ✅ Present   | `lucee.runtime.PageSource` | `lucee-coverage-lucee7x.jar` |
| 8.0+          | ❌ Removed   | `lucee.runtime.source.PageSource` | `lucee-coverage.jar` |

Each bundle is built with the same reflection-based code but identified for its target version group.

## Proposed Future Solution (Phase 2: Version-Specific Compilation)

### Critical Note: Lucee 8 Bundle Mode Limitation

**Phase 2 planning must account for this architectural change:**
- **Lucee 5.3-7.x:** Have `lucee.runtime.engine.ExecutionLog` interface → can implement directly
- **Lucee 8.0+:** Removed the ExecutionLog interface → bundle mode cannot work

**Solutions for Phase 2:**
1. **Lucee 5.3-7.x bundles:** Compile with true ExecutionLog implementation
2. **Lucee 8.x:** Either:
   - Don't provide OSGi bundle for Lucee 8+ (recommend agent mode only)
   - Investigate if Lucee 8 has alternative extension mechanism
   - Or provide Lucee 8 bundle in pure agent form (not OSGi)

### Implementation via Gradle Profiles

Create separate compile configurations for each Lucee version group, allowing:
1. Each bundle to compile against its native Lucee version
2. Direct implementation of the `ExecutionLog` interface where it exists (Lucee 5-7)
3. Full compatibility with OSGi loader expectations on supported versions

### Gradle Configuration Example

```gradle
// Define compile profiles for each Lucee version
def luceeProfiles = [
    lucee53: [version: '5.3.9.183', outputName: 'lucee-coverage-lucee53.jar'],
    lucee6x: [version: '6.2.3.35', outputName: 'lucee-coverage-lucee6x.jar'],
    lucee7x: [version: '7.4.4.212', outputName: 'lucee-coverage-lucee7x.jar'],
    lucee8x: [version: '8.0.0.310', outputName: 'lucee-coverage.jar']
]

// Generate separate source sets and compile tasks for each profile
luceeProfiles.each { profile, config ->
    // Create profile-specific sourceSets
    sourceSets."${profile}" {
        java.srcDirs = ['src/main/java']
        resources.srcDirs = ['src/main/resources']
        compileClasspath = configurations."${profile}CompileOnly"
    }
    
    // Create profile-specific compile task
    task "compile${profile.capitalize()}"(type: JavaCompile) {
        source = sourceSets.main.java
        classpath = configurations."${profile}CompileOnly"
        destinationDir = file("${buildDir}/classes/${profile}")
    }
    
    // Create profile-specific bundle jar
    task "bundleJar${profile.capitalize()}"(type: Jar) {
        archiveFileName = config.outputName
        from("${buildDir}/classes/${profile}")
        from { configurations.runtimeClasspath
            .findAll { it.name.contains('asm') }
            .collect { it.isDirectory() ? it : zipTree(it) } }
        // ... manifest and other configuration ...
    }
}

// Dependencies for each profile
configurations {
    lucee53CompileOnly.extendsFrom compileOnly
    lucee6xCompileOnly.extendsFrom compileOnly
    lucee7xCompileOnly.extendsFrom compileOnly
    lucee8xCompileOnly.extendsFrom compileOnly
}

dependencies {
    lucee53CompileOnly 'org.lucee:lucee:5.3.9.183'
    lucee6xCompileOnly 'org.lucee:lucee:6.2.3.35'
    lucee7xCompileOnly 'org.lucee:lucee:7.4.4.212'
    lucee8xCompileOnly 'org.lucee:lucee:8.0.0.310'
    
    lucee53CompileOnly 'javax.servlet:javax.servlet-api:4.0.1'
    lucee53CompileOnly 'javax.servlet.jsp:javax.servlet.jsp-api:2.3.3'
    // ... repeat for other profiles ...
}
```

### Build Commands

```bash
# Build single-version bundles
gradle bundleJarLucee53  # → lucee-coverage-lucee53.jar
gradle bundleJarLucee6x  # → lucee-coverage-lucee6x.jar
gradle bundleJarLucee7x  # → lucee-coverage-lucee7x.jar
gradle jar               # → lucee-coverage.jar (Lucee 8.x, default)

# Build all bundles
gradle allBundles

# Build everything (agent, all bundles, CommandBox module)
gradle allArtifacts

# Build release distribution
gradle dist
```

### Source Code Adjustments Needed

For Phase 2 to work, the source code needs to handle the `ExecutionLog` interface conditionally:

**Current approach (Phase 1):**
```java
// Compile against Lucee 8.0, use our stub interface
implements io.github.xdecock.luceecoverage.ExecutionLog
```

**Future approach (Phase 2):**
```java
// Profile: lucee53, lucee6x, lucee7x
implements lucee.runtime.engine.ExecutionLog

// Profile: lucee8x (or conditional)
// Don't implement ExecutionLog; use alternative registration
```

This would require either:
1. Conditional compilation using Java preprocessor or Gradle plugins
2. Multiple source file variants (e.g., `LineRecorder-impl.java`, `LineRecorder-impl-lucee8.java`)
3. Generated source code using annotation processors

## Release Process

### Current (Phase 1)
```bash
gradle build          # Compile with reflection
gradle dist           # Create distribution zip
# Contents:
#   - lucee-coverage-agent.jar (recommended, works everywhere)
#   - lucee-coverage.jar (Lucee 8.x bundle, reflection-based)
#   - lucee-coverage-lucee7x.jar (Lucee 7.x bundle, reflection-based)
#   - lucee-coverage-lucee6x.jar (Lucee 6.x bundle, reflection-based)
#   - lucee-coverage-lucee53.jar (Lucee 5.3 bundle, reflection-based)
#   - lucee-config.json
#   - bin/, cfml/
#   - lucee-coverage-sbom.cdx.json
```

### Future (Phase 2)
```bash
gradle allBundles      # Compile all 4 versions separately
gradle agentJar        # Build agent (single build)
gradle dist            # Create distribution zip
# Contents: same as Phase 1, but bundles compiled natively
```

## Testing Strategy

### Agent Mode (all versions)
```bash
test/integration.sh run lucee-coverage-agent.jar 5.3.9.183 6.2.3.35 7.4.4.212 8.0.0.310
```
- ✅ Expected: All tests PASS on all versions

### Bundle Mode (version-specific)
```bash
test/integration.sh run --bundle lucee-coverage-lucee53.jar 5.3.9.183
test/integration.sh run --bundle lucee-coverage-lucee6x.jar 6.2.3.35
test/integration.sh run --bundle lucee-coverage-lucee7x.jar 7.4.4.212
test/integration.sh run --bundle lucee-coverage.jar 8.0.0.310
```
- Current: ⚠️ Reflection-based, needs validation
- Future: ✅ Expected: All tests PASS on respective versions

## Decision Matrix

| Aspect | Phase 1 (Current) | Phase 2 (Future) |
|--------|------------------|-----------------|
| **Complexity** | Simple | Moderate |
| **Build time** | ~30s | ~2min (4× compiles) |
| **OSGi compatibility** | Reflection-based | Direct implementation |
| **Bundle size** | Identical (all use reflection) | Smaller (native code only) |
| **Support effort** | Low | Moderate |
| **User experience** | Recommend agent mode | No preference (both work) |

## Recommendation

**Phase 1 (Current):** Use reflection-based multi-build approach.
- Simplifies release process
- Fully focuses on agent mode (recommended anyway)
- Bundle mode provided for edge cases
- Clear upgrade path when OSGi support requirements change

**When to move to Phase 2:**
- If bundle mode becomes critical for users
- If Lucee OSGi loader requires exact interface types (not reflection)
- If performance differences justify native implementations

## Implementation Checklist

- [x] Phase 1: Reflection-based source code working
- [x] Phase 1: Agent mode tested on all versions (5.3-8.0+)
- [x] Phase 1: Build tasks for version-specific bundles added
- [x] Phase 1: Documentation (this file) created
- [ ] Phase 1: Integration tests for bundle mode (all versions)
- [ ] Phase 2: Gradle profile system designed and implemented
- [ ] Phase 2: Version-specific compilation working
- [ ] Phase 2: Release process validated with multi-build
- [ ] Phase 2: OSGi bundle mode tested on all versions

## References

- [Gradle multi-module builds](https://docs.gradle.org/current/userguide/multi_project_builds.html)
- [Gradle source set configuration](https://docs.gradle.org/current/userguide/java_plugin.html#source_sets)
- [Gradle profiles/properties](https://docs.gradle.org/current/userguide/gradle_command_line_arguments.html)
- [OSGi bundle requirements](https://www.osgi.org/resources/specifications/)
- [Lucee version history](https://lucee.org/downloads)
