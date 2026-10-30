// SPDX-License-Identifier: GPL-3.0-or-later
// A classic script so the website's initScripts() hook can also run it after
// replacing page content. Cache imports and catalogues across those updates.
(() =>
{
  const scriptURL = document.currentScript.src;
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
    const resize = () => state.resizePopup?.();
    window.addEventListener('resize', resize);
    window.addEventListener('scroll', resize, true);
    window.visualViewport?.addEventListener('resize', resize);
    window.visualViewport?.addEventListener('scroll', resize);
    state.dismissInstalled = true;
  }

  function load(indexURL)
  {
    if (!state.catalogues.has(indexURL))
    {
      const pending = Promise.all([
        import(new URL('search-core.js', scriptURL).href),
        fetch(indexURL).then(response =>
        {
          if (!response.ok) throw new Error(`Search index: ${response.status}`);
          return response.json();
        })
      ]).then(([core, entries]) => core.createSearcher(entries)).catch(error =>
      {
        state.catalogues.delete(indexURL);
        throw error;
      });
      state.catalogues.set(indexURL, pending);
    }
    return state.catalogues.get(indexURL);
  }

  for (const control of document.querySelectorAll('.fd-search'))
  {
    if (state.controls.has(control)) continue;
    state.controls.add(control);
    // Website navigation is replaced with the document content. Standalone
    // documentation has no slot and keeps the generator's original placement.
    const slot = control.closest('#content')?.querySelector('.nav-search-slot');
    if (slot) slot.append(control);
    const input = control.querySelector('input');
    const popup = control.querySelector('.fd-search-popup');
    const results = control.querySelector('.fd-search-results');
    const status = control.querySelector('.fd-search-status');
    // Capture the page's base now: client-side navigation can change it later.
    const root = new URL(control.dataset.docsRoot, document.baseURI);
    const indexURL = new URL(control.dataset.searchIndex, document.baseURI).href;
    let generation = 0;
    let selected = -1;
    let matches = [];
    const batchSize = 30;

    function resizePopup()
    {
      const viewport = window.visualViewport;
      const bottom = viewport ? viewport.offsetTop + viewport.height : window.innerHeight;
      const left = viewport?.offsetLeft ?? 0;
      popup.style.maxWidth = `${Math.max(control.clientWidth, control.getBoundingClientRect().right - left - 12)}px`;
      popup.style.maxHeight = `${Math.max(0, bottom - popup.getBoundingClientRect().top - 12)}px`;
    }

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

    function appendBatch()
    {
      const start = results.children.length;
      const end = Math.min(start + batchSize, matches.length);
      const fragment = document.createDocumentFragment();
      for (let index = start; index < end; index++)
      {
        const entry = matches[index];
        const item = document.createElement('li');
        item.setAttribute('role', 'presentation');
        const link = document.createElement('a');
        link.id = `fd-search-result-${index}`;
        link.setAttribute('role', 'option');
        link.setAttribute('aria-selected', 'false');
        link.setAttribute('aria-posinset', String(index + 1));
        link.setAttribute('aria-setsize', String(matches.length));
        link.tabIndex = -1;
        link.href = new URL(entry.url, root).href;
        link.textContent = entry.qualifiedName;
        const args = document.createElement('span');
        args.className = 'fd-search-arguments';
        const signature = entry.signatureArguments;
        args.textContent = signature === '()' ? ''
          : signature ?? (entry.arguments ? ` (${entry.arguments} args)` : '');
        const tail = document.createElement('span');
        tail.className = 'fd-search-signature-tail';
        tail.textContent = entry.signatureTail ?? '';
        const context = document.createElement('small');
        context.className = 'fd-search-module';
        context.textContent = entry.module;
        link.append(args, tail, context);
        link.addEventListener('pointermove', event =>
        {
          if (event.pointerType !== 'touch' && state.pointerMoved) select(index);
        });
        link.addEventListener('pointerdown', event => event.preventDefault());
        item.append(link);
        fragment.append(item);
      }
      results.append(fragment);
      status.textContent = matches.length
        ? `${end} of ${matches.length} matches · ↑ ↓ to select · Enter to open`
        : 'No matching features.';
    }

    function select(index, scroll = false)
    {
      const links = [...results.querySelectorAll('a')];
      selected = index;
      links.forEach((link, i) => link.setAttribute('aria-selected', String(i === index)));
      if (links[index])
      {
        input.setAttribute('aria-activedescendant', links[index].id);
        if (scroll) links[index].scrollIntoView({ block: 'nearest' });
      }
      else input.removeAttribute('aria-activedescendant');
    }

    async function update()
    {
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
      select(-1);
      status.textContent = 'Loading search…';
      open();
      try
      {
        const search = await load(indexURL);
        if (current !== generation || !control.isConnected || document.activeElement !== input) return;
        matches = search(input.value);
        appendBatch();
        select(matches.length ? 0 : -1);
        results.scrollTop = 0;
      }
      catch (error)
      {
        if (current !== generation || !control.isConnected) return;
        status.textContent = 'Search could not load. Type or focus the field to retry.';
        console.error(error);
      }
    }

    input.addEventListener('focus', update);
    results.addEventListener('scroll', () =>
    {
      if (!popup.hidden && results.scrollHeight - results.scrollTop - results.clientHeight < 120
          && results.children.length < matches.length) appendBatch();
    });
    input.addEventListener('input', update);
    input.addEventListener('click', () => { if (popup.hidden) update(); });
    control.addEventListener('focusout', event =>
    {
      if (!control.contains(event.relatedTarget)) close();
    });
    input.addEventListener('keydown', event =>
    {
      if (event.isComposing) return;
      const links = [...results.querySelectorAll('a')];
      if (event.key === 'ArrowDown' || event.key === 'ArrowUp')
      {
        event.preventDefault();
        if (popup.hidden) update();
        else if (links.length)
        {
          const next = selected + (event.key === 'ArrowDown' ? 1 : -1);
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
    // The website can insert the control before its script has finished loading.
    if (document.activeElement === input) update();
  }
})();
