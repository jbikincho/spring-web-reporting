/*
 * Behaviour of the report pages. Based on the script of report-js (MIT),
 * https://github.com/jbikincho/report-js, extended with live updates.
 *
 * The server renders all HTML. This script counts and filters rows, loads details
 * when they come into view, and merges new rows while a run is in progress.
 */
(function () {
  'use strict';

  const $ = (selector, root = document) => root.querySelector(selector);
  const $$ = (selector, root = document) => [...root.querySelectorAll(selector)];

  // ---------- both kinds of pages

  const dateFormat = new Intl.DateTimeFormat(undefined, { dateStyle: 'medium', timeStyle: 'medium' });

  /** Dates arrive in UTC and are shown in the reader's time zone. */
  function formatTimes(root) {
    $$('time', root).forEach((t) => { t.textContent = dateFormat.format(new Date(t.dateTime)); });
  }

  /** Calls load() again and again, with a pause after each answer. Nothing is loaded while the tab is hidden. */
  function poll(pauseMs, load) {
    const sleep = () => new Promise((resolve) => setTimeout(resolve, pauseMs));
    const visible = () => new Promise((resolve) => {
      if (!document.hidden) { resolve(); return; }
      document.addEventListener('visibilitychange', resolve, { once: true });
    });
    (async () => {
      let more = true;
      while (more) {
        await sleep();
        await visible();
        more = await load();
      }
    })();
  }

  async function fetchPage(url) {
    const response = await fetch(url, { signal: AbortSignal.timeout(15000) });
    if (!response.ok) throw new Error('HTTP ' + response.status);
    return new DOMParser().parseFromString(await response.text(), 'text/html');
  }

  formatTimes(document);

  // ---------- suite list and run list

  function startList() {
    const zone = $('input[name=tz]');
    if (zone) zone.value = Intl.DateTimeFormat().resolvedOptions().timeZone;

    const live = $('#live');
    let shown = null;
    poll(5000, async () => {
      try {
        const fresh = $('#live', await fetchPage(location.href));
        if (fresh && fresh.innerHTML !== shown && !live.contains(document.activeElement)) {
          shown = fresh.innerHTML;
          live.innerHTML = shown;
          formatTimes(live);
        }
      } catch (e) { /* tried again in 5 seconds */ }
      return true;
    });
  }

  // ---------- report

  function startReport() {
    const MAX_OPENED_FAILURES = 20;
    const STATUSES = ['failed', 'skipped', 'passed', 'running'];
    const path = document.body.dataset.path;
    const results = $('#results');
    const strip = $('#strip');
    const search = $('#q');
    const empty = $('#empty');
    const toggleAll = $('#toggle-all');
    const lightbox = $('#lightbox');

    let filter = 'all';
    let openedFailures = 0;
    let finished = document.body.dataset.finished === 'true';

    const rows = () => $$('.test', results);
    const detailOf = (li) => $('.test-detail', li);

    // --- details

    const detailObserver = new IntersectionObserver((entries) => {
      entries.filter((e) => e.isIntersecting).forEach((e) => {
        detailObserver.unobserve(e.target);
        loadDetail(e.target);
      });
    }, { rootMargin: '400px' });

    async function loadDetail(detail) {
      const id = detail.closest('.test').id.slice(2);
      try {
        const page = await fetchPage(`${path}/results/${id}/details`);
        detail.replaceChildren(...page.body.childNodes);
      } catch (e) {
        detail.innerHTML = '<p class="note">The details could not be loaded. Close and open the test to try again.</p>';
        detail.dataset.failed = 'true';
      }
    }

    function setOpen(li, open) {
      const detail = detailOf(li);
      if (!detail) return;
      li.classList.toggle('open', open);
      detail.hidden = !open;
      $('.test-row', li).setAttribute('aria-expanded', String(open));
      if (open && (!detail.hasChildNodes() || detail.dataset.failed)) {
        delete detail.dataset.failed;
        detail.innerHTML = '<p class="note">Loading…</p>';
        detailObserver.observe(detail);
      }
    }

    /** Opens the first failures. With very many of them, the rest stay closed to keep the page readable. */
    function openFailure(li) {
      if (li.dataset.status === 'failed' && openedFailures < MAX_OPENED_FAILURES) {
        openedFailures++;
        setOpen(li, true);
      }
    }

    // --- counts, strip and filter

    function formatDuration(ms) {
      if (ms < 1000) return ms + ' ms';
      const s = ms / 1000;
      if (s < 60) return s.toFixed(s < 10 ? 2 : 1) + ' s';
      const whole = Math.round(s);
      if (whole < 3600) return `${Math.floor(whole / 60)} min ${whole % 60} s`;
      return `${Math.floor(whole / 3600)} h ${Math.floor((whole % 3600) / 60)} min`;
    }

    function count(list) {
      const counts = { all: list.length, failed: 0, skipped: 0, passed: 0, running: 0 };
      list.forEach((li) => { counts[li.dataset.status]++; });
      return counts;
    }

    function element(tag, className, text) {
      const e = document.createElement(tag);
      e.className = className;
      e.textContent = text;
      return e;
    }

    function refresh() {
      const all = rows();
      const counts = count(all);
      $$('.filter').forEach((button) => {
        const n = counts[button.dataset.filter];
        $('b', button).textContent = n;
        button.disabled = n === 0 && button.dataset.filter !== 'all' && button.dataset.filter !== filter;
      });
      $('.f-running').hidden = counts.running === 0 && filter !== 'running';

      $$('.cls', results).forEach((section) => {
        const list = $$('.test', section);
        const own = count(list);
        const time = list.reduce((sum, li) => sum + Number(li.dataset.duration), 0);
        $('.cls-counts', section).replaceChildren(
          ...STATUSES.filter((s) => own[s]).map((s) => element('span', 'cc cc-' + s, `${own[s]} ${s}`)),
          element('span', 'dur', formatDuration(time)));
      });

      strip.classList.toggle('dense', all.length > 400);
      strip.replaceChildren(...all
        .sort((a, b) => a.dataset.order - b.dataset.order || (a.id < b.id ? -1 : 1))
        .map((li) => {
          const cell = element('a', 'cell c-' + li.dataset.status, '');
          const name = `${$('.st-icon .sr', li).textContent}: ${li.dataset.groupName}, ${$('.test-name', li).textContent}`;
          cell.href = '#' + li.id;
          cell.title = name;
          cell.append(element('span', 'sr', name));
          return cell;
        }));
      applyFilter();
    }

    function applyFilter() {
      const query = search.value.trim().toLowerCase();
      const hidden = new Set();
      rows().forEach((li) => {
        li.hidden = !((filter === 'all' || li.dataset.status === filter)
          && (!query || li.dataset.search.includes(query)));
        if (li.hidden) hidden.add('#' + li.id);
      });
      $$('.cls', results).forEach((section) => { section.hidden = !$('.test:not([hidden])', section); });
      $$('.cell', strip).forEach((cell) => { cell.classList.toggle('dim', hidden.has(cell.getAttribute('href'))); });
      empty.textContent = rows().length ? 'No tests match this filter.'
        : finished ? 'This run has no results.' : 'There are no results yet.';
      empty.hidden = rows().length > hidden.size;
    }

    function setFilter(name) {
      filter = name;
      $$('.filter').forEach((b) => b.setAttribute('aria-pressed', String(b.dataset.filter === name)));
      applyFilter();
    }

    function jumpTo(id) {
      const li = document.getElementById(id);
      if (!li || !li.classList.contains('test')) return;
      if (li.hidden) { search.value = ''; setFilter('all'); }
      setOpen(li, true);
      const calm = window.matchMedia('(prefers-reduced-motion: reduce)').matches;
      li.scrollIntoView({ behavior: calm ? 'auto' : 'smooth', block: 'start' });
      $('.test-row', li).focus({ preventScroll: true });
      history.replaceState(null, '', '#' + id);
    }

    // --- live updates

    function groupFor(row) {
      const existing = $$('.cls', results).find((s) => s.dataset.group === row.dataset.group);
      if (existing) return existing;
      const section = $('#group-template').content.firstElementChild.cloneNode(true);
      section.dataset.group = row.dataset.group;
      $('.cls-name', section).textContent = row.dataset.groupName;
      $('.cls-pkg', section).textContent = row.dataset.groupPackage;
      // At the end, so that nothing moves while somebody is reading.
      results.insertBefore(section, empty);
      return section;
    }

    /** Adds the row, or replaces the older version of it. Returns false when nothing changed. */
    function merge(incoming) {
      const row = document.importNode(incoming, true);
      const old = document.getElementById(row.id);
      if (!old) {
        $('.tests', groupFor(row)).append(row);
        openFailure(row);
        return true;
      }
      if (Number(old.dataset.version) >= Number(row.dataset.version)) return false;
      const wasOpen = old.classList.contains('open');
      const hadFocus = old.contains(document.activeElement);
      const becameFailed = old.dataset.status !== 'failed';
      old.replaceWith(row);
      if (wasOpen) setOpen(row, true);
      else if (becameFailed) openFailure(row);
      if (hadFocus) $('.test-row', row).focus({ preventScroll: true });
      return true;
    }

    function startUpdates() {
      let since = document.body.dataset.since;
      let summary = null;
      poll(2000, async () => {
        try {
          const page = await fetchPage(`${path}/updates?since=${encodeURIComponent(since)}`);
          const freshSummary = $('#summary', page).innerHTML;
          if (freshSummary !== summary) {
            summary = freshSummary;
            $('#summary').innerHTML = summary;
            formatTimes($('#summary'));
            document.title = page.title;
          }
          const changed = $$('.test', page).map(merge).some(Boolean);
          if (changed) refresh();
          since = page.body.dataset.since;
          $('#connection').hidden = true;
          // One more round after the end, for results that were being saved at that moment.
          const done = finished;
          finished = page.body.dataset.finished === 'true';
          if (finished) applyFilter();
          return !done;
        } catch (e) {
          $('#connection').hidden = false;
          return true;
        }
      });
    }

    // --- events. They are handled on the containers, because rows come and go.

    results.addEventListener('click', (event) => {
      const row = event.target.closest('.test-row');
      if (row) {
        const li = row.closest('.test');
        setOpen(li, !li.classList.contains('open'));
        return;
      }
      const unclamp = event.target.closest('.unclamp');
      if (unclamp) {
        $('.clamped', unclamp.parentElement).classList.remove('clamped');
        unclamp.remove();
        return;
      }
      const shot = event.target.closest('.shot');
      if (shot) {
        $('img', lightbox).src = $('img', shot).src;
        $('img', lightbox).alt = $('img', shot).alt;
        $('.lb-caption', lightbox).textContent = shot.dataset.caption;
        lightbox.showModal();
      }
    });
    lightbox.addEventListener('click', (event) => { if (event.target === lightbox) lightbox.close(); });
    strip.addEventListener('click', (event) => {
      const cell = event.target.closest('.cell');
      if (!cell) return;
      event.preventDefault();
      jumpTo(cell.getAttribute('href').slice(1));
    });
    $$('.filter').forEach((button) => button.addEventListener('click', () => setFilter(button.dataset.filter)));
    search.addEventListener('input', applyFilter);
    toggleAll.addEventListener('click', () => {
      const expand = toggleAll.textContent === 'Expand all';
      rows().filter((li) => !li.hidden).forEach((li) => setOpen(li, expand));
      toggleAll.textContent = expand ? 'Collapse all' : 'Expand all';
    });

    refresh();
    rows().forEach(openFailure);
    if (location.hash) jumpTo(location.hash.slice(1));
    if (!finished) startUpdates();
  }

  if (document.body.dataset.page === 'report') startReport();
  if (document.body.dataset.page === 'list') startList();
})();
