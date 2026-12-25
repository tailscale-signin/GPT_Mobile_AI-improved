// domutils 3 has no release with the deep-document fixes (GHSA-42h4-gpjh-8xhf and related).
// domutils 4 has them, but no longer re-exports these domhandler helpers, which the current
// cheerio-select and css-select releases still read from domutils. Remove this package when
// cheerio publishes a release that uses domutils 4 directly.
export * from 'domutils-patched';
export { hasChildren, isCDATA, isComment, isDocument, isTag, isText } from 'domhandler';
