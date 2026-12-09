# API feature search

`Docs.java` writes `search-index.json` with the generated documentation.
Each entry contains `name`, `qualifiedName`, `module`, `signatureArguments` (display-only argument names and types), `signatureTail` (display-only feature kind and result type), and a `url` relative to the documentation root.
Constructors display `is`, functions display `=>` followed by their result type, and fields display their type, following the documentation page's signature rules.
By default, the catalogue includes visible declarations and overloads with generated pages, whether or not they have documentation comments.
Each declaration has one canonical destination.
Linked inherited members also appear under their receiver's qualified name, with an “Inherited from …” label and a link to the dedicated declaration page.
Their optional `inheritedFrom` field names the declaring feature; argument/type-parameter entries and applicable-universe extensions do not get inherited aliases.
Aliases may share a destination, and declarations rank ahead of inherited aliases when relevance is equal.
Hidden enclosing features are excluded as well; `-ignoreVisibility` retains its usual meaning.
Type features use the existing documentation URLs.

`search.js` initializes the generated search controls, loads the catalogue on focus, and reuses it across the website's dynamic page updates.
On the website, it moves the control into the navigation bar's `.nav-search-slot` between the breadcrumbs and navigation arrows.
Without a navigation slot (standalone docs or the legacy Java server), it keeps the content placement.
`search-core.js` matches names locally and ranks all results, prioritizing exact and prefix matches over other subsequences.
The popup renders 30 matches initially and appends batches of 30 when scrolling or moving the keyboard selection past the rendered rows.
It uses the remaining viewport height, and empty argument lists are not displayed.
Operator characters remain literal.
The attached popup selects its first result automatically; arrow keys change the selection, Enter opens it, and Escape or leaving the control dismisses it.
Only actual pointer movement changes selection to a hovered row; a stationary pointer does not override the initial or keyboard selection, even when rows scroll underneath it.
Clicking always opens the clicked row.

## Build and serving

The API documentation targets in `docs.mk` download fuzzysort and its license into `build/downloads/fuzzysort-4.0.2/`, verifying pinned SHA-256 checksums before publishing each file.
The generator hashes scripts and catalogue together and writes `search/<hash>/`; HTML and relative imports use that bundle.
Changing an input changes its URLs and the browser's catalogue cache key.
Root `search-index.json` is a build output.
Downloads are reused until the build directory is cleaned (or the dependency rules change).
A first build requires network access, `wget`, and either `sha256sum` or `shasum -a 256` (provided by macOS); npm is not required.
On macOS, install `wget` with `brew install wget` if it is not already available.
`make debug_api_docs` generates and serves standalone docs with relative search URLs.
Serve standalone docs over HTTP so the browser can fetch JSON and import JavaScript modules.

For bare website pages, bundles are served at `<docs-root>-search/<hash>/`, e.g. `/docs-search/<hash>/`.
The `flang_dev` Makefile publishes these under `templates/` for fzweb's existing static-file handler.
The generator's `-no-search` option omits the search control and assets for documentation builds that do not deploy search.
The HTML supplies the documentation root separately, so result links resolve into the correct documentation tree.

fzweb caches bundles with `Cache-Control: public, max-age=31536000, immutable`.
Website pages explicitly request `search-index.json.gz`, served as JSON with `Content-Encoding: gzip`; browsers decode it automatically.
There is no encoding negotiation.
JavaScript stays uncompressed; standalone docs request plain JSON.

Docker-build staging replaces published search assets with only the current bundle and `current.txt` marker; it is not an in-place production deployment.
Older generator outputs remain until cleaning but are not republished.
On load failure, search checks the marker with `no-store`: a different version prompts a tab reload, otherwise normal retry applies.
Initial loading times out after 15 seconds (including the matcher import and catalogue body); the failure-only version check times out after 5 seconds, and failed catalogue loads are evicted so subsequent input or focus can retry.
No polling, automatic reload, or hot-swapping occurs.
fzweb also serves the marker with `Cache-Control: no-store` and never publicly caches session-bearing HTML through this mechanism.

## Tests

From the Fuzion repository, with Node.js 22 or newer:

```sh
make test_docs_search
```

After generating documentation, validate the existing output without rebuilding or downloading anything:

```sh
make validate_docs_search
```

Validation checks catalogue fields and destinations, bundle assets and gzip contents, and exactly one search control with current bundle references on every generated page, including the module overview.
The consistency workflow runs both targets after its existing documentation build.
These tests use Node's built-in runner, not a browser; they do not exercise keyboard/pointer behavior or provide exhaustive JSON-escaping coverage.

## Downloaded dependency

`fuzzysort.js` is the minified ESM build of **fuzzysort 4.0.2**, downloaded from `https://cdn.jsdelivr.net/npm/fuzzysort@4.0.2/fuzzysort.min.js`.
Its MIT license is downloaded as `fuzzysort.LICENSE`.
The version, URLs, and checksums are defined in `docs.mk` and must be updated together when upgrading.
Neither downloaded file is committed.
All browser assets are served locally; visitors do not contact the CDN.
