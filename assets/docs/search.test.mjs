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
 * Source of docs/search.test
 *
 *---------------------------------------------------------------------*/

// Regression tests for the Fuzion-specific matching rules, not browser behavior.
// Small fixed catalogues isolate ranking, operator identity, and display metadata
// from changes to the generated API docs. Run with make test_docs_search; the
// consistency workflow also runs these after its documentation build.
import assert from 'node:assert/strict';
import test from 'node:test';
import { pathToFileURL } from 'node:url';
// Test the staged module beside its downloaded dependency, just as the browser
// loads it. The Make target supplies the path to support a custom BUILD_DIR.
const { createSearcher } = await import(process.env.DOC_SEARCH_CORE
  ? pathToFileURL(process.env.DOC_SEARCH_CORE).href
  : new URL('../../build/apidocs/search/search-core.js', import.meta.url).href);

const encoder = { name: 'encode_to_str', qualifiedName: 'encodings.base64.encode_to_str' };
const entries = [
  { name: 'encode_to_string', qualifiedName: 'other.encode_to_string' },
  encoder,
  { name: 'infix +', qualifiedName: 'i32.infix +' },
  { name: 'infix *', qualifiedName: 'i32.infix *' },
  { name: 'infix ≤', qualifiedName: 'i32.infix ≤' },
  { name: 'infix −', qualifiedName: 'i32.infix −' },
  { name: 'infix -', qualifiedName: 'i32.infix -' }
];
const search = createSearcher(entries);

test('inherited receiver queries work while equally relevant declarations rank first', () =>
{
  const declaration = { name: 'or_default', qualifiedName: 'switch.or_default', url: 'switch/or_default/' };
  const inherited = { ...declaration, qualifiedName: 'option.or_default', inheritedFrom: 'switch' };
  const own = { name: 'or_else', qualifiedName: 'option.or_else', url: 'option/or_else/' };
  const search = createSearcher([inherited, own, declaration]);
  assert.equal(search('option.or_default')[0], inherited);
  assert.equal(search('or_default')[0], declaration);
  assert.ok(search('option.or').includes(inherited));
  assert.ok(search('option.or').includes(own));
  assert.equal(search('option.or_default')[0].url, declaration.url);
  assert.equal(search('option.or_default')[0].inheritedFrom, 'switch');
});

test('qualified, short, prefix and abbreviated names find the encoder', () =>
{
  for (const query of ['encodings.base64.encode_to_str', 'encode_to_str',
    'base64.encode', 'b64enc', 'ENCODE_TO_STR'])
  {
    assert.equal(search(query)[0], encoder, query);
  }
  // Ambiguous abbreviations need to find the target, not promise first place.
  assert.ok(search('ets').includes(encoder));
});

test('operators retain their literal identity', () =>
{
  // Include lookalike minus signs: library normalization must not conflate
  // distinct Fuzion operators, even when the query is a single character.
  for (const operator of ['*', '+', '≤', '−', '-'])
  {
    for (const query of [operator, `infix ${operator}`])
    {
      assert.deepEqual(search(query).map(entry => entry.name), [`infix ${operator}`]);
    }
  }
});

test('empty and unmatched queries produce no results', () =>
{
  assert.deepEqual(search('  '), []);
  assert.deepEqual(search('xyzxyzxyz'), []);
});

test('an exact operator precedes longer operators containing it', () =>
{
  const longer = { name: 'infix *°', qualifiedName: 'u8.infix *°' };
  const exact = { name: 'infix *', qualifiedName: 'numeric.infix *' };
  assert.equal(createSearcher([longer, exact])('*')[0], exact);
});

test('return all matches while retaining distinct overloads', () =>
{
  // Identical searchable names must not collapse separate destinations or be
  // truncated by the old 20-result cap; pagination belongs to the UI alone.
  const overloads = Array.from({ length: 30 }, (_, index) => ({
    name: 'foo', qualifiedName: 'example.foo', url: `${index}/`
  }));
  const matches = createSearcher(overloads)('foo');
  assert.equal(matches.length, 30);
  assert.equal(new Set(matches.map(entry => entry.url)).size, 30);
});

test('argument signatures are display metadata, not search targets', () =>
{
  const entry = {
    name: 'encode', qualifiedName: 'base64.encode',
    signatureArguments: '(payload Sequence u8)', signatureTail: ' => String'
  };
  const search = createSearcher([entry]);
  assert.equal(search('encode')[0].signatureArguments, entry.signatureArguments);
  assert.equal(search('encode')[0].signatureTail, ' => String');
  assert.deepEqual(search('String'), []);
  assert.deepEqual(search('payload'), []);
  assert.deepEqual(search('Sequence'), []);
});
