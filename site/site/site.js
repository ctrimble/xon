import {
  copy, decodeXml, decodeXon, MarkupError, toXml, toXon,
} from './xon.js';
import { paint } from './paint.js';

const $ = (id) => document.getElementById(id);

// Pointing at an element marks it on both sides.

for (const pair of document.querySelectorAll('.pair')) {
  let marked = [];
  const point = (event) => {
    const element = event.type === 'pointerleave' ? null : event.target.closest('.el');
    for (const old of marked) old.classList.remove('on');
    marked = element ? [...pair.querySelectorAll(`[data-n="${element.dataset.n}"]`)] : [];
    for (const now of marked) now.classList.add('on');
  };
  pair.addEventListener('pointerover', point);
  pair.addEventListener('pointerleave', (event) => {
    if (event.pointerType === 'mouse') point(event);
  });
}

// The kinds of document become tabs. Without this script they are links, and every one is shown.

{
  const list = document.querySelector('.tabs');
  const tabs = [...list.querySelectorAll('a')];
  const panels = tabs.map((tab) => $(tab.hash.slice(1)));
  const show = (i, focus = false) => {
    tabs.forEach((tab, j) => {
      tab.setAttribute('aria-selected', String(i === j));
      tab.tabIndex = i === j ? 0 : -1;
      panels[j].hidden = i !== j;
    });
    if (focus) tabs[i].focus();
  };
  const remember = (i) => {
    try {
      history.replaceState(null, '', tabs[i].hash);
    } catch {
      // Then the address stays as it was.
    }
  };
  const fromAddress = () => panels.findIndex((panel) => '#' + panel.id === location.hash);
  list.setAttribute('role', 'tablist');
  document.querySelector('.folder').classList.add('tabbed');
  tabs.forEach((tab, i) => {
    tab.setAttribute('role', 'tab');
    tab.id = `tab-${panels[i].id}`;
    tab.setAttribute('aria-controls', panels[i].id);
    panels[i].setAttribute('role', 'tabpanel');
    panels[i].setAttribute('aria-labelledby', tab.id);
    tab.addEventListener('click', (event) => {
      event.preventDefault();
      show(i);
      remember(i);
    });
    tab.addEventListener('keydown', (event) => {
      const last = tabs.length - 1;
      const to = {
        ArrowRight: i === last ? 0 : i + 1, ArrowLeft: i === 0 ? last : i - 1, Home: 0, End: last, ' ': i,
      }[event.key];
      if (to === undefined) return;
      event.preventDefault();
      show(to, true);
      remember(to);
    });
    panels[i].querySelector('.next').addEventListener('click', (event) => {
      event.preventDefault();
      const to = (i + 1) % tabs.length;
      show(to);
      remember(to);
      tabs[to].focus({ preventScroll: true });
      list.scrollIntoView();
    });
  });
  const start = fromAddress();
  show(Math.max(0, start));
  if (start >= 0) list.scrollIntoView();
  addEventListener('hashchange', () => {
    const i = fromAddress();
    if (i >= 0) show(i);
  });
}

// The converter

{
  const COLOR_LIMIT = 100_000; // Longer text stays in one color, to keep up with typing.
  const KEEP_LIMIT = 200_000;
  const sides = Object.fromEntries(['xml', 'xon'].map((name) => {
    const pane = $('pane-' + name);
    const edit = pane.querySelector('.edit');
    return [name, {
      name, edit, area: $(name), shown: edit.querySelector('pre'), mistake: $('mistake-' + name), size: $('size-' + name),
    }];
  }));
  let source = 'xml';
  let waiting = 0;

  const follow = ({ area, shown }) => {
    shown.style.transform = `translate(${-area.scrollLeft}px, ${-area.scrollTop}px)`;
  };
  const color = (side) => {
    const { area, shown, edit, name, size } = side;
    const plain = area.value.length > COLOR_LIMIT;
    edit.classList.toggle('plain', plain);
    shown.innerHTML = plain ? '' : paint(area.value, name);
    size.textContent = `${new TextEncoder().encode(area.value).length.toLocaleString('en')} bytes`;
    follow(side);
  };

  function convert() {
    const from = sides[source];
    const to = sides[source === 'xml' ? 'xon' : 'xml'];
    const options = { tidy: $('tidy').checked, attributes: $('attributes').value };
    to.mistake.textContent = '';
    color(from);
    try {
      to.area.value = (source === 'xml' ? toXon : toXml)(from.area.value, options);
      from.mistake.textContent = '';
      to.edit.classList.remove('stale');
    } catch (e) {
      if (!(e instanceof MarkupError)) console.error(e);
      from.mistake.textContent = from.area.value.trim() === '' ? ''
        : e.line ? `Line ${e.line}, column ${e.column}: ${e.message}` : `This didn’t convert: ${e.message}`;
      if (from.area.value.trim() === '') to.area.value = '';
      to.edit.classList.toggle('stale', from.area.value.trim() !== '');
    }
    from.edit.classList.remove('stale');
    color(to);
    try {
      if (from.area.value.length < KEEP_LIMIT) {
        localStorage.setItem('xon-converter', JSON.stringify({ source, text: from.area.value }));
      }
    } catch {
      // Then the text lasts as long as the page.
    }
  }

  function load(name, text) {
    source = name;
    sides[name].area.value = text;
    convert();
    for (const side of Object.values(sides)) {
      side.area.scrollTop = 0;
      side.area.scrollLeft = 0;
      follow(side);
    }
  }

  /** The text of an example, from the page itself. */
  const example = (id) => $(id).querySelector('.xml code').textContent + '\n';

  /** Which format a file is in, and its text. Both can begin with <?xml, so it has to read as XON. */
  const opened = (name, bytes) => {
    if (/\.xon$/i.test(name)) return ['xon', decodeXon(bytes)];
    try {
      const text = decodeXon(bytes);
      toXml(text);
      return ['xon', text];
    } catch {
      const { text } = decodeXml(bytes);
      return [/^[\ufeff\s]*</.test(text) ? 'xml' : 'xon', text];
    }
  };

  for (const side of Object.values(sides)) {
    side.area.addEventListener('scroll', () => follow(side), { passive: true });
    side.area.addEventListener('input', () => {
      source = side.name;
      $('sample').value = '';
      color(side);
      clearTimeout(waiting);
      waiting = setTimeout(convert, Math.min(400, side.area.value.length / 500));
    });
    const button = $('copy-' + side.name);
    const label = button.innerHTML;
    button.addEventListener('click', async () => {
      try {
        await navigator.clipboard.writeText(side.area.value);
        button.textContent = 'Copied';
      } catch {
        side.area.focus();
        side.area.select();
        button.textContent = 'Selected, now copy';
      }
      setTimeout(() => { button.innerHTML = label; }, 1800);
    });
  }
  $('tidy').addEventListener('change', convert);
  $('attributes').addEventListener('change', () => {
    if (source === 'xon') {
      try {
        const own = sides.xon.area;
        own.value = copy(own.value, { attributes: $('attributes').value });
      } catch (e) {
        if (!(e instanceof MarkupError)) throw e; // It is shown when the text is converted.
      }
    }
    convert();
  });
  $('sample').addEventListener('change', (event) => {
    if (event.target.value) load('xml', example(event.target.value));
    else load(source, '');
  });
  $('open').addEventListener('change', async (event) => {
    const [file] = event.target.files;
    if (!file) return;
    event.target.value = '';
    $('sample').value = '';
    try {
      const [name, text] = opened(file.name, new Uint8Array(await file.arrayBuffer()));
      load(name, text.replace(/^\ufeff/, '').replace(/\r\n?/g, '\n'));
    } catch (e) {
      sides[source].mistake.textContent = `${file.name}: ${e.message}`;
    }
  });
  for (const link of document.querySelectorAll('[data-open]')) {
    link.addEventListener('click', (event) => {
      event.preventDefault();
      $('sample').value = link.dataset.open;
      load('xml', example(link.dataset.open));
      $('convert').scrollIntoView();
      sides.xml.area.focus({ preventScroll: true });
    });
  }

  document.querySelector('.converter').hidden = false;
  let kept = null;
  try {
    kept = JSON.parse(localStorage.getItem('xon-converter'));
  } catch {
    // Start from the example.
  }
  const samples = [...$('sample').options].map((option) => option.value).filter(Boolean);
  if (typeof kept?.text === 'string' && kept.text.trim() && Object.hasOwn(sides, kept.source)) {
    $('sample').value = kept.source === 'xml' ? samples.find((id) => example(id) === kept.text) ?? '' : '';
    load(kept.source, kept.text);
  } else {
    $('sample').value = 'pom';
    load('xml', example('pom'));
  }
}
