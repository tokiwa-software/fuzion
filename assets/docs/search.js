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
      if (state.activeControl && !state.activeControl.contains(event.target)) state.closePopup();
    });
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
    const input = control.querySelector('input');
    const popup = control.querySelector('.fd-search-popup');
    const results = control.querySelector('.fd-search-results');
    const status = control.querySelector('.fd-search-status');
    // Capture the page's base now: client-side navigation can change it later.
    const root = new URL(control.dataset.docsRoot, document.baseURI);
    const indexURL = new URL(control.dataset.searchIndex, document.baseURI).href;
    let generation = 0;
    let selected = -1;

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
      }
    }

    function open()
    {
      if (state.activeControl && state.activeControl !== control) state.closePopup();
      state.activeControl = control;
      state.closePopup = close;
      popup.hidden = false;
      control.classList.add('is-open');
      input.setAttribute('aria-expanded', 'true');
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
        // Preload on focus, but keep the popup closed until there is a query.
        load(indexURL).catch(() => {});
        return;
      }
      const current = ++generation;
      results.replaceChildren();
      select(-1);
      status.textContent = 'Loading search…';
      open();
      try
      {
        const search = await load(indexURL);
        if (current !== generation || !control.isConnected || document.activeElement !== input) return;
        const matches = search(input.value);
        status.textContent = matches.length ? `${matches.length} results · ↑ ↓ to select · Enter to open` : 'No matching features.';
        for (const [index, entry] of matches.entries())
        {
          const item = document.createElement('li');
          item.setAttribute('role', 'presentation');
          const link = document.createElement('a');
          link.id = `fd-search-result-${index}`;
          link.setAttribute('role', 'option');
          link.tabIndex = -1;
          link.href = new URL(entry.url, root).href;
          link.textContent = entry.qualifiedName;
          const args = document.createElement('span');
          args.className = 'fd-search-arguments';
          args.textContent = entry.signatureArguments ?? ` (${entry.arguments} args)`;
          const context = document.createElement('small');
          context.className = 'fd-search-module';
          context.textContent = entry.module;
          link.append(args, context);
          link.addEventListener('pointermove', () => select(index));
          link.addEventListener('pointerdown', event => event.preventDefault());
          item.append(link);
          results.append(item);
        }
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
          select(Math.max(0, Math.min(next, links.length - 1)), true);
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
