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
 * Source of docs/search-core
 *
 *---------------------------------------------------------------------*/

// Name-only API search, independent of the DOM so ranking can be tested in Node.
// Adapt fuzzysort's subsequence matching to Fuzion names and literal operators;
// argument and result signatures remain display metadata, not search targets.
// fuzzysort is downloaded at build time; see fuzzysort.LICENSE.
import fuzzysort from './fuzzysort.js';

// Prepare an immutable catalogue once, then reuse it across keystrokes. Returning
// original entries keeps signature metadata available without indexing it.
export function createSearcher(entries)
{
  const targets = fuzzysort.snapshot(entries, { keys: ['name', 'qualifiedName'] });
  // Return every ranked match so the UI can append rows without rerunning search.
  return function search(query)
  {
    query = query.trim();
    if (!query) return [];
    const lower = query.toLowerCase();
    // Guard against fuzzysort normalizing distinct operator symbols.
    // This checks literal presence anywhere in the qualified name, not matched
    // positions, order, or repetition; fuzzy matching still determines relevance.
    const symbols = [...query].filter(c => !/[\p{L}\p{N}\s_.]/u.test(c));
    // Keep weak abbreviations, but filter score-0 operator rejections explicitly
    // because the permissive threshold would otherwise retain those too.
    return fuzzysort.go(query, targets, {
      limit: Infinity, // Rank all matches; the popup renders them in batches.
      threshold: 0,
      scoreFn: result =>
      {
        const entry = result.obj;
        if (!symbols.every(c => entry.qualifiedName.includes(c))) return 0;
        const names = [entry.name.toLowerCase(), entry.qualifiedName.toLowerCase()];
        // A bare operator query should rank '*' ahead of variants such as '*°',
        // even though the declared short name includes an 'infix' prefix.
        const operator = /^(?:infix|prefix|postfix) (.+)$/.exec(names[0]);
        if (operator) names.push(operator[1]);
        // fuzzysort scores are at most 1: separate tiers ensure an exact name
        // beats a prefix, and a prefix beats even a strong abbreviation match.
        const tier = names.includes(lower) ? 3
          : names.some(name => name.startsWith(lower)) ? 2 : 0;
        return tier + result.score;
      }
    }).filter(result => result.score > 0)
      // Prefer declarations only on equal relevance: a qualified receiver query
      // must still rank its inherited member ahead of a weaker declaring name.
      .sort((a, b) => b.score - a.score || Number(!!a.obj.inheritedFrom) - Number(!!b.obj.inheritedFrom))
      .map(result => result.obj);
  };
}
