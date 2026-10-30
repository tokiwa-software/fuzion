// SPDX-License-Identifier: GPL-3.0-or-later
import assert from 'node:assert/strict';
import test from 'node:test';
import { pathToFileURL } from 'node:url';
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

test('qualified, short, prefix and abbreviated names find the encoder', () =>
{
  for (const query of ['encodings.base64.encode_to_str', 'encode_to_str',
    'base64.encode', 'b64enc', 'ENCODE_TO_STR'])
  {
    assert.equal(search(query)[0], encoder, query);
  }
  assert.ok(search('ets').includes(encoder));
});

test('operators retain their literal identity', () =>
{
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
  const overloads = Array.from({ length: 30 }, (_, arguments_) => ({
    name: 'foo', qualifiedName: 'example.foo', arguments: arguments_, url: `${arguments_}/`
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
