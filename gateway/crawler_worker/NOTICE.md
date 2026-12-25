# Local Gateway reader images

Choose **Prepare** on the PC for a reader. Gateway does not fetch, rebuild or activate a new image as a side effect of a model call. The CLI equivalent from the Gateway directory is `python -m v14.crawler_worker prepare core --confirm`. Repeat with `browser` or `documents` as needed. Use `python -m v14.crawler_worker probe` to verify installed readers.

* Core runs Scrapy only to find links and metadata. Trafilatura, Mozilla Readability, Scrapling and Crawl4AI operate on the same captured HTML.
* Browser runs Crawlee with Playwright on a captured snapshot. External assets stay blocked. Inline script results are always partial. The sandbox must be active. If Chromium cannot launch in the Docker environment, the probe fails and this reader remains unavailable.
* Documents uses Poppler, Docling Parse and local English Tesseract OCR. Text readers cover at most 200 pages and OCR covers at most three. Coverage is partial. No model files are downloaded at runtime.

The build targets Docker Desktop Linux amd64. Preparation uses the PC's default local Docker daemon with isolated CLI settings. The base images are digest-pinned. Python wheels and npm packages, including indirect dependencies, are version-locked and hash-checked. Preparation verifies the installed Python package set and retains a version report plus the npm integrity lock in the image. OS libraries and the Chromium executable come from the distribution and Playwright installers during preparation. A successful functional probe records the immutable local image ID. No registry signature or live web rendering attestation is implied.

Runtime containers receive one bounded input on stdin without access to source URLs from request metadata, host mounts, tokens, model credentials, Docker sockets or external networking. The host always checks the original body hash and worker identity before using a response. Only the host can schedule additional requests. Retained results belong to the requesting job.

## Updating dependency locks

Review direct pins in each profile's .in file. Regenerate the corresponding .lock with the command printed in its header, targeting CPython 3.12 and Debian Bookworm on Linux amd64. For Node packages, update package.json and run `npm install --package-lock-only --ignore-scripts --no-audit --no-fund`. Review changes, rebuild the profiles and re-run functional probes before release. These maintenance steps never run during normal setup.

## Attribution

This product includes software developed by UncleCode (https://x.com/unclecode) as part of the Crawl4AI project (https://github.com/unclecode/crawl4ai).

Mozilla Readability and jsdom carry their package notices under node_modules. Python package license files and metadata remain in site-packages. System package notices remain under /usr/share/doc. These images are built locally. Review every component's redistribution terms before publishing built images.
