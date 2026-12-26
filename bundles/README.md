# Version-Specific Bundle Deployments

This directory contains OSGi bundle JARs built for different Lucee version groups. Use the bundle that matches your Lucee version:

## Deployment Options

### 1. **Agent Mode (RECOMMENDED)** ⭐
Use `lucee-coverage-agent.jar` with the `-javaagent` JVM option:
```
java -javaagent:/path/to/lucee-coverage-agent.jar ...
```
- ✅ Works on **all Lucee versions** (5.3 through 8.0+)
- ✅ Single build, no version-specific concerns
- ✅ No configuration needed
- ✅ Modern approach using Java instrumentation

### 2. **Bundle Mode (OSGi Plugin)**
Deploy one of the version-specific bundles as a Lucee OSGi plugin:

| Bundle | Lucee Version | Notes |
|--------|---------------|-------|
| `lucee-coverage.jar` | 8.0+ | Default bundle for Lucee 8.0 and later |
| `lucee-coverage-lucee7x.jar` | 7.0-7.4 | For Lucee 7.x servers |
| `lucee-coverage-lucee6x.jar` | 6.0-6.2 | For Lucee 6.x servers |
| `lucee-coverage-lucee53.jar` | 5.3-5.4 | For Lucee 5.3 servers |

**To use a version-specific bundle:**
1. Download the appropriate JAR file
2. Copy to Lucee's `lib` directory or use Lucee's admin console to install
3. Configure via `lucee-config.json` (see root directory)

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
