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
 * Source of docs/search
 *
 *---------------------------------------------------------------------*/

// Browser UI for the API feature search: load the generated catalogue on demand,
// show signatures in a progressively rendered popup, and coordinate keyboard and
// pointer selection. Matching and ranking live in search-core.js.
// This is a classic script because the website's initScripts() hook reloads it
// after replacing page content; standalone docs use the same initialization.
(() =>
{
  // Keep expensive catalogue preparation across page changes without retaining
  // removed controls. Re-executing this script must not attach handlers twice.
  const state = window.fuzionDocsSearch ??= {
    catalogues: new Map(),
    controls: new WeakSet()
  };
  if (!state.dismissInstalled)
  {
    document.addEventListener('pointerdown', event =>
    {
      state.pointerPosition = { x: event.clientX, y: event.clientY, id: event.pointerId };
      if (state.activeControl && !state.activeControl.contains(event.target)) state.closePopup();
    });
    // Layout changes and keyboard scrolling can dispatch pointer events without
    // physical movement. Track coordinates across the whole document, including
    // while the dropdown is closed, so those events cannot change selection.
    document.addEventListener('pointermove', event =>
    {
      const previous = state.pointerPosition;
      state.pointerMoved = previous && previous.id === event.pointerId
        ? previous.x !== event.clientX || previous.y !== event.clientY
        : event.movementX !== 0 || event.movementY !== 0;
      state.pointerPosition = { x: event.clientX, y: event.clientY, id: event.pointerId };
    }, true);
    // One set of document-level handlers serves whichever control is current,
    // rather than retaining per-page closures after each content replacement.
    const resize = event =>
    {
      // Scrolling the results does not move the input.
      if (!state.activeControl?.isConnected) return;
      if (event.type === 'scroll' && event.target instanceof Node
          && state.activeControl.contains(event.target)) return;
      state.resizePopup?.();
    };
    window.addEventListener('resize', resize);
    window.addEventListener('scroll', resize, true);
    window.visualViewport?.addEventListener('resize', resize);
    window.visualViewport?.addEventListener('scroll', resize);
    state.dismissInstalled = true;
  }

  // Abort network work and bound the whole operation: imports cannot be aborted,
  // but a stalled import must not leave a cached catalogue pending forever.
  async function withTimeout(action, milliseconds = 15000)
  {
    const controller = new AbortController();
    let timer;
    const timeout = new Promise((_, reject) =>
    {
      timer = setTimeout(() =>
      {
        controller.abort();
        reject(new Error('Search loading timed out'));
      }, milliseconds);
    });
    try
    {
      return await Promise.race([action(controller.signal), timeout]);
    }
    finally
    {
      clearTimeout(timer);
    }
  }

  // Cache the promise as well as its result to share concurrent first searches.
  // Key by URL so different bundle versions never share the wrong catalogue.
  function load(indexURL)
  {
    if (!state.catalogues.has(indexURL))
    {
      const pending = withTimeout(signal => Promise.all([
        import(new URL('search-core.js', indexURL).href),
        fetch(indexURL, { signal }).then(response =>
        {
          if (!response.ok) throw new Error(`Search index: ${response.status}`);
          return response.json();
        })
      ]).then(([core, entries]) =>
      {
        // The generator emits relative page URLs. Reject a corrupted catalogue
        // before rendering any rows, rather than accepting executable links or
        // silently dropping entries and making result counts misleading.
        const base = new URL(indexURL);
        for (const entry of entries)
        {
          const path = entry.url;
          if (typeof path !== 'string' || !path || path !== path.trim()
              || /^(?:[a-z][a-z0-9+.-]*:|[\\/])/i.test(path))
            throw new Error('Search index contains a non-relative destination');
          const url = new URL(path, base);
          if (!/^https?:$/.test(url.protocol) || url.origin !== base.origin || url.search || url.hash)
            throw new Error('Search index contains an unsafe destination');
        }
        return core.createSearcher(entries);
      })).catch(error =>
      {
        // A transient failure must not poison later attempts for this page.
        state.catalogues.delete(indexURL);
        throw error;
      });
      state.catalogues.set(indexURL, pending);
    }
    return state.catalogues.get(indexURL);
  }

  // Check only after a load failure, not on every search. A retired bundle needs
  // a tab reload, not a mixture of old UI code and new matching code or data.
  async function newerDeployment(indexURL)
  {
    try
    {
      const markerURL = new URL('../current.txt', indexURL);
      const version = await withTimeout(async signal =>
      {
        const response = await fetch(markerURL, { cache: 'no-store', signal });
        return response.ok ? (await response.text()).trim() : '';
      }, 5000);
      return /^[0-9a-f]{64}$/.test(version)
        && new URL(`${version}/`, markerURL).href !== new URL('.', indexURL).href;
    }
    catch
    {
      // Offline, or a server without the marker: keep the normal retry message.
      return false;
    }
  }

  for (const control of document.querySelectorAll('.fd-search'))
  {
    if (state.controls.has(control)) continue;
    // Website navigation is replaced with the document content. Standalone
    // documentation has no slot and keeps the generator's original placement.
    const slot = control.closest('#content')?.querySelector('.nav-search-slot');
    if (slot) slot.append(control);
    const input = control.querySelector('input');
    const popup = control.querySelector('.fd-search-popup');
    const results = control.querySelector('.fd-search-results');
    const status = control.querySelector('.fd-search-status');
    // Initialization can run repeatedly and multiple controls can coexist.
    // Keep IDs unique across the document, including dynamically replaced pages.
    state.nextId = (state.nextId ?? 0) + 1;
    const prefix = `fd-search-${state.nextId}`;
    input.id = `${prefix}-input`;
    results.id = `${prefix}-results`;
    input.setAttribute('aria-controls', results.id);
    // Capture the page's base now: client-side navigation can change it later.
    const root = new URL(control.dataset.docsRoot, document.baseURI);
    const indexURL = new URL(control.dataset.searchIndex, document.baseURI).href;
    let generation = 0;
    let selected = -1;
    let matches = [];
    let links = [];
    const batchSize = 30;

    // The input can sit beside navigation arrows, not at the viewport's right
    // edge. Account for that offset and the mobile keyboard's visual viewport
    // so a wide popup remains readable without introducing page scrolling.
    function resizePopup()
    {
      if (popup.hidden || !control.isConnected) return;
      const viewport = window.visualViewport;
      const bottom = viewport ? viewport.offsetTop + viewport.height : window.innerHeight;
      const left = viewport?.offsetLeft ?? 0;
      // Finish geometry reads before writing styles to avoid forced relayout.
      const rect = control.getBoundingClientRect();
      const top = popup.getBoundingClientRect().top;
      const width = `${Math.max(control.clientWidth, rect.right - left - 12)}px`;
      const height = `${Math.max(0, bottom - top - 12)}px`;
      if (popup.style.maxWidth !== width) popup.style.maxWidth = width;
      if (popup.style.maxHeight !== height) popup.style.maxHeight = height;
    }

    // Invalidate pending searches too: an outstanding fetch must not repopulate
    // results after Escape, loss of focus, or navigation to another control.
    function close()
    {
      generation++;
      popup.hidden = true;
      control.classList.remove('is-open');
      input.setAttribute('aria-expanded', 'false');
      input.removeAttribute('aria-activedescendant');
      if (state.activeControl === control)
      {
        state.activeControl = null;
        state.closePopup = null;
        state.resizePopup = null;
      }
    }

    // Route global dismissal and viewport updates to only the visible control.
    function open()
    {
      if (state.activeControl && state.activeControl !== control) state.closePopup();
      state.activeControl = control;
      state.closePopup = close;
      state.resizePopup = resizePopup;
      popup.hidden = false;
      control.classList.add('is-open');
      input.setAttribute('aria-expanded', 'true');
      resizePopup();
    }

    // Rank once per query, but create DOM nodes only as browsing needs them.
    // Keep the original ranked indexes so selection survives batch boundaries.
    function appendBatch()
    {
      const start = links.length;
      const end = Math.min(start + batchSize, matches.length);
      const fragment = document.createDocumentFragment();
      for (let index = start; index < end; index++)
      {
        const entry = matches[index];
        const item = document.createElement('li');
        item.setAttribute('role', 'presentation');
        const link = document.createElement('a');
        link.id = `${prefix}-result-${index}`;
        link.setAttribute('role', 'option');
        link.setAttribute('aria-selected', 'false');
        // Expose the full result count even though most rows are not in the DOM.
        link.setAttribute('aria-posinset', String(index + 1));
        link.setAttribute('aria-setsize', String(matches.length));
        link.tabIndex = -1;
        link.href = new URL(entry.url, root).href;
        // Signatures can contain operator characters and type syntax; treat all
        // catalogue text as text, never as HTML assembled from feature names.
        link.textContent = entry.qualifiedName;
        const args = document.createElement('span');
        args.className = 'fd-search-arguments';
        const signature = entry.signatureArguments;
        args.textContent = signature === '()' ? '' : signature;
        const tail = document.createElement('span');
        tail.className = 'fd-search-signature-tail';
        tail.textContent = entry.signatureTail ?? '';
        const context = document.createElement('small');
        context.className = 'fd-search-module';
        context.textContent = entry.inheritedFrom
          ? `Inherited from ${entry.inheritedFrom} · ${entry.module}` : entry.module;
        link.append(args, tail, context);
        links.push(link);
        item.append(link);
        fragment.append(item);
      }
      results.append(fragment);
    }

    // Keep DOM focus in the input so arrows do not interrupt typing. The active
    // descendant communicates the same selection to assistive technology.
    function select(index, scroll = false)
    {
      if (selected !== index)
      {
        links[selected]?.setAttribute('aria-selected', 'false');
        selected = index;
        links[index]?.setAttribute('aria-selected', 'true');
        if (links[index]) input.setAttribute('aria-activedescendant', links[index].id);
        else input.removeAttribute('aria-activedescendant');
      }
      if (scroll) links[index]?.scrollIntoView({ block: 'nearest' });
    }

    // Loading can finish after another keystroke, dismissal, or page change.
    // Only the latest request for a still-focused, attached control may render.
    async function update()
    {
      select(-1);
      links = [];
      if (!input.value.trim())
      {
        close();
        results.replaceChildren();
        matches = [];
        // Preload on focus, but keep the popup closed until there is a query.
        load(indexURL).catch(() => {});
        return;
      }
      const current = ++generation;
      results.replaceChildren();
      matches = [];
      status.textContent = 'Loading search…';
      open();
      try
      {
        const search = await load(indexURL);
        if (current !== generation || !control.isConnected || document.activeElement !== input) return;
        matches = search(input.value);
        appendBatch();
        // Announce the query's total once, not every batch a user scrolls through.
        status.textContent = matches.length
          ? `${matches.length} matches · ↑ ↓ to select · Enter to open`
          : 'No matching features.';
        select(matches.length ? 0 : -1);
        results.scrollTop = 0;
      }
      catch (error)
      {
        if (current !== generation || !control.isConnected) return;
        const updated = await newerDeployment(indexURL);
        if (current !== generation || !control.isConnected) return;
        status.textContent = updated
          ? 'Search has been updated. Reload this tab to use it.'
          : 'Search could not load. Type or focus the field to retry.';
        console.error(error);
      }
    }

    input.addEventListener('focus', update);
    results.addEventListener('pointermove', event =>
    {
      const link = event.target.closest('a');
      if (link && results.contains(link) && event.pointerType !== 'touch' && state.pointerMoved)
        select(Number(link.getAttribute('aria-posinset')) - 1);
    });
    // Delegation covers future batches too. Preserve input focus without
    // intercepting clicks: the clicked link, not the selected row, must navigate.
    results.addEventListener('pointerdown', event =>
    {
      const link = event.target.closest('a');
      if (link && results.contains(link)) event.preventDefault();
    });
    results.addEventListener('scroll', () =>
    {
      // Append just before the bottom, rather than making users hit a hard stop.
      if (!popup.hidden && control.isConnected
          && results.scrollHeight - results.scrollTop - results.clientHeight < 120
          && links.length < matches.length) appendBatch();
    });
    input.addEventListener('input', update);
    input.addEventListener('click', () => { if (popup.hidden) update(); });
    control.addEventListener('focusout', event =>
    {
      if (!control.contains(event.relatedTarget)) close();
    });
    input.addEventListener('keydown', event =>
    {
      // Enter and arrows belong to the input method while composing text.
      if (event.isComposing) return;
      if (event.key === 'ArrowDown' || event.key === 'ArrowUp')
      {
        event.preventDefault();
        if (popup.hidden) update();
        else if (links.length)
        {
          const next = selected + (event.key === 'ArrowDown' ? 1 : -1);
          // Keyboard-only users must be able to reach unrendered matches too.
          if (next >= links.length && links.length < matches.length) appendBatch();
          select(Math.max(0, Math.min(next, matches.length - 1)), true);
        }
      }
      if (event.key === 'Enter' && !popup.hidden && links[selected])
      {
        event.preventDefault();
        links[selected].click();
      }
      if (event.key === 'Escape')
      {
        event.preventDefault();
        close();
      }
    });
    // Reveal only after relocation, IDs and event handlers are ready; without JS
    // the generated control stays hidden instead of presenting a dead input.
    state.controls.add(control);
    control.hidden = false;
    // The website can insert the control before its script has finished loading.
    if (document.activeElement === input) update();
  }
})();
