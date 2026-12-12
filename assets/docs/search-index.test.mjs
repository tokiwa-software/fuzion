/*

This file is part of the Fuzion language implementation.

The Fuzion language implementation is free software: you can redistribute it
and/or modify it under the terms of the GNU General Public License as published
by the Free Software Foundation, version 3 of the License.

The Fuzion language implementation is distributed in the hope that it will be
useful, but WITHOUT ANY WARRANTY; without even the implied warranty of
MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.  See the GNU General Public
License for more details.

You should have received a copy of the GNU General Public License along with The
Fuzion language implementation.  If not, see <https://www.gnu.org/licenses/>.

*/

/*-----------------------------------------------------------------------
 *
 * Tokiwa Software GmbH, Germany
 *
 * Source of docs/search-index.test
 *
 *---------------------------------------------------------------------*/

// Check the generator's output, not browser interactions. Reuse an existing docs
// build so these integration checks need neither downloads nor another build.
import assert from 'node:assert/strict';
import { existsSync, readFileSync, readdirSync, realpathSync, statSync } from 'node:fs';
import { resolve, join, sep } from 'node:path';
import { fileURLToPath } from 'node:url';
import { gunzipSync } from 'node:zlib';
import { before, test } from 'node:test';

let root;
let version;
const read = path => readFileSync(path, 'utf8');

before(() =>
{
  const directory = process.env.DOC_SEARCH_DOCS
    ?? fileURLToPath(new URL('../../build/apidocs_web/', import.meta.url));
  assert.ok(existsSync(join(directory, 'index.html')),
    'Generated docs are missing; build the apidocs_web/index.html target first.');
  root = realpathSync(directory);
  version = read(join(root, 'search/current.txt')).trim();
  assert.match(version, /^[0-9a-f]{64}$/, 'Invalid search version marker');
});

test('catalogue entries point to generated pages and the bundle is complete', () =>
{
  const catalogue = read(join(root, 'search-index.json'));
  const entries = JSON.parse(catalogue);
  assert.ok(Array.isArray(entries) && entries.length > 0, 'Empty or invalid catalogue');
  const urls = new Set();
  const identities = new Set();
  for (const entry of entries)
  {
    for (const key of ['name', 'qualifiedName', 'module', 'signatureArguments', 'signatureTail', 'url'])
    {
      assert.equal(typeof entry[key], 'string', `Invalid ${key} in ${JSON.stringify(entry)}`);
    }
    assert.ok(entry.name && entry.qualifiedName && entry.module, 'Missing feature identity');
    if (entry.inheritedFrom !== undefined)
      assert.ok(typeof entry.inheritedFrom === 'string' && entry.inheritedFrom, 'Invalid inherited declaration name');
    // Different receivers can legitimately link to the same declaration page.
    const identity = JSON.stringify([entry.qualifiedName, entry.module, entry.signatureArguments,
      entry.signatureTail, entry.url, entry.inheritedFrom ?? '']);
    assert.ok(!identities.has(identity), `Duplicate search entry: ${entry.qualifiedName}`);
    identities.add(identity);
    if (urls.has(entry.url)) continue;
    urls.add(entry.url);
    const url = new URL(entry.url, 'https://docs.invalid/');
    assert.ok(entry.url && !/^(?:[a-z][a-z0-9+.-]*:|[\\/])/i.test(entry.url) && url.origin === 'https://docs.invalid'
      && !url.search && !url.hash, `Not a relative page URL: ${entry.url}`);
    // This is a URL path, not form data: '+' is a literal filename character.
    const target = resolve(root, decodeURIComponent(entry.url));
    assert.ok(target.startsWith(root + sep), `Destination escapes docs: ${entry.url}`);
    assert.ok(statSync(target).isFile(), `Missing destination: ${entry.url}`);
    assert.ok(realpathSync(target).startsWith(root + sep), `Destination symlink escapes docs: ${entry.url}`);
  }
  const bundle = join(root, 'search', version);
  for (const name of ['search.js', 'search-core.js', 'fuzzysort.js', 'fuzzysort.LICENSE'])
  {
    assert.ok(statSync(join(bundle, name)).isFile(), `Missing bundled asset: ${name}`);
  }
  assert.equal(read(join(bundle, 'search-index.json')), catalogue, 'Bundle contains a different catalogue');
  assert.deepEqual(gunzipSync(readFileSync(join(bundle, 'search-index.json.gz'))), Buffer.from(catalogue),
    'Compressed catalogue differs from plain JSON');
});

test('inherited members are contextual aliases, not arguments or universe extensions', () =>
{
  const entries = JSON.parse(read(join(root, 'search-index.json')));
  const inherited = entries.find(e => e.qualifiedName === 'option.or_default');
  const declaration = entries.find(e => e.qualifiedName === 'switch.or_default' && !e.inheritedFrom);
  assert.equal(inherited?.inheritedFrom, 'switch');
  assert.ok(declaration);
  assert.equal(inherited.url, declaration.url);
  assert.ok(entries.some(e => e.qualifiedName === 'String.split' && !e.inheritedFrom));
  assert.ok(entries.some(e => e.qualifiedName === 'String.as_string' && !e.inheritedFrom));
  const overloads = entries.filter(e => e.qualifiedName === 'option.as_string');
  assert.ok(overloads.length >= 2 && new Set(overloads.map(e => e.url)).size === overloads.length);
  assert.ok(!entries.some(e => e.qualifiedName === 'option.T' || e.qualifiedName === 'option.memoize'));
  // An actual inherited member remains searchable even if a universe extension
  // has the same basename (Sequence.min versus the applicable universe min).
  assert.ok(entries.some(e => e.qualifiedName === 'option.min' && e.inheritedFrom === 'Sequence'));
});

// The generator writes index.html pages; do not scan retained bundles or parse
// arbitrary HTML with a new dependency just to recognize its fixed control markup.
function* pages(directory)
{
  for (const entry of readdirSync(directory, { withFileTypes: true }))
  {
    const path = join(directory, entry.name);
    if (entry.isDirectory() && path !== join(root, 'search')) yield* pages(path);
    else if (entry.isFile() && entry.name === 'index.html') yield path;
  }
}

test('every generated page has one search control referencing the current bundle', () =>
{
  for (const path of pages(root))
  {
    const html = read(path);
    const controls = [...html.matchAll(/\bclass=(["'])(.*?)\1/gs)]
      .filter(match => match[2].split(/\s+/).includes('fd-search'));
    assert.equal(controls.length, 1, `Expected one search control: ${path}`);
    assert.match(html, /<div class="fd-search" hidden\b/, `Search must stay hidden until initialized: ${path}`);
    assert.match(html, /data-docs-root="[^"]+"/, `Missing documentation root: ${path}`);
    const index = html.match(/data-search-index="([^"]+)"/)?.[1];
    assert.ok(index?.endsWith(`/${version}/search-index.json`)
      || index?.endsWith(`/${version}/search-index.json.gz`), `Wrong catalogue reference: ${path}`);
    const script = index.replace(/search-index\.json(?:\.gz)?$/, 'search.js');
    assert.ok(html.includes(`<script src="${script}"></script>`), `Wrong search script reference: ${path}`);
  }
});
