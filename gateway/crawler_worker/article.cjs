// No script execution or external resource loading.
const { JSDOM } = require('jsdom');
const { Readability } = require('@mozilla/readability');
const { readFileSync } = require('node:fs');
const dom = new JSDOM(readFileSync(0, 'utf8'));
try {
    const article = new Readability(dom.window.document, { maxElemsToParse: 40000 }).parse();
    process.stdout.write((article?.textContent ?? '').slice(0, 60001));
} finally {
    dom.window.close();
}
