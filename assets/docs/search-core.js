// SPDX-License-Identifier: GPL-3.0-or-later
// Feature-name search. fuzzysort 4.0.2 is downloaded alongside this module;
// see fuzzysort.LICENSE and https://github.com/farzher/fuzzysort.
import fuzzysort from './fuzzysort.js';

export function createSearcher(entries)
{
  const targets = fuzzysort.snapshot(entries, { keys: ['name', 'qualifiedName'] });
  return function search(query)
  {
    query = query.trim();
    if (!query) return [];
    const lower = query.toLowerCase();
    // Operators are literal, even where fuzzysort normalizes lookalike symbols.
    const symbols = [...query].filter(c => !/[\p{L}\p{N}\s_.]/u.test(c));
    return fuzzysort.go(query, targets, {
      limit: 0, // Rank all matches; the popup renders them in batches.
      threshold: 0,
      scoreFn: result =>
      {
        const entry = result.obj;
        if (!symbols.every(c => entry.qualifiedName.includes(c))) return 0;
        const names = [entry.name.toLowerCase(), entry.qualifiedName.toLowerCase()];
        const operator = /^(?:infix|prefix|postfix) (.+)$/.exec(names[0]);
        if (operator) names.push(operator[1]);
        const tier = names.includes(lower) ? 3
          : names.some(name => name.startsWith(lower)) ? 2 : 0;
        return tier + result.score;
      }
    }).filter(result => result.score > 0).map(result => result.obj);
  };
}
