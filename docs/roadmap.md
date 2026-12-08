# Roadmap

These are the next steps after 2.0, roughly in priority order. Nothing here is a promise of a
date – follow the [issues](https://github.com/robdoes-dev/kmp-resources/issues) for the current state.

## Next

- Feedback from the first real-world projects decides the next steps.
- Take [`composeResourcesOutput: build`](gradle/generation.md#generating-into-the-build-directory) out of
  experimental, once projects using it have reported back.

## Later

- Rename support for Java sources (`R.string.*` in `.java` files).
- Markup (`<b>`, `<xliff:g>`) in texts.
- Modules with strings in both `composeResources` and `res` (the import blocks them today).
- Compatibility runs for older IDE versions and with Gradle on Java 17.

## Ideas (out of scope for now)

- **Live sync with hosted strings** – connect the catalog to translation platforms through their API instead of
  exchanging [XLIFF files](translation.md).
