# Version-Specific Bundle Deployments

This directory contains OSGi bundle JARs built for different Lucee version groups.

## ⭐ Deployment Options

### 1. **Agent Mode (RECOMMENDED FOR ALL VERSIONS)** ⭐⭐⭐
Use `lucee-coverage-agent.jar` with the `-javaagent` JVM option:
```
java -javaagent:/path/to/lucee-coverage-agent.jar ...
```
- ✅ Works on **all Lucee versions** (5.3 through 8.0+)
- ✅ Single build, no version-specific concerns
- ✅ No configuration needed
- ✅ Modern Java instrumentation approach
- ✅ **TESTED AND FULLY WORKING** on all versions

**This is the recommended deployment for maximum compatibility.**

### 2. **Bundle Mode (OSGi Plugin) - Limited Support**

⚠️ **Bundle mode has limitations:**

| Lucee Version | Status | Bundle | Notes |
|---------------|--------|--------|-------|
| 5.3-5.4 | ⚠️ Untested | `lucee-coverage-lucee53.jar` | Reflection-based; needs validation |
| 6.0-6.2 | ⚠️ Untested | `lucee-coverage-lucee6x.jar` | Reflection-based; needs validation |
| 7.0-7.4 | ⚠️ Untested | `lucee-coverage-lucee7x.jar` | Reflection-based; needs validation |
| **8.0+** | ❌ **NOT SUPPORTED** | `lucee-coverage.jar` | Lucee 8 removed ExecutionLog interface (architectural change) |

**Why Bundle Mode Doesn't Work on Lucee 8+:**
- Lucee 8.0 removed the `lucee.runtime.engine.ExecutionLog` interface
- Lucee's OSGi loader expects this exact interface type
- Our stub interface (in our package) doesn't satisfy Lucee's runtime type checking
- This is an architectural limitation, not a code bug

**To attempt using a bundle (5.3-7.x only):**
1. Download the appropriate JAR file for your Lucee version
2. Copy to Lucee's `lib` directory or use Lucee's admin console to install
3. Configure via `lucee-config.json` (see root directory)
4. Restart Lucee

## Why Multiple Bundles?

- **Lucee 5.3-7.x**: Include the `lucee.runtime.engine.ExecutionLog` interface
- **Lucee 8.0+**: Removed the `ExecutionLog` interface (uses different extension model)
- Each bundle compiles against its target Lucee version to handle these differences

## Troubleshooting

### "Class not found: ExecutionLog"
- You're using the wrong bundle version
- Check your Lucee version and select the correct bundle
- Or use **Agent Mode** (works everywhere)

### Bundle not loading
- Ensure the JAR is in the correct Lucee `lib` directory
- Check Lucee logs for OSGi errors
- Try **Agent Mode** as an alternative

## Recommendation

**Use Agent Mode** for simplicity, compatibility, and reduced maintenance burden. The bundle mode is provided for environments where Java agent instrumentation is not permitted.
