// Node test for the announcement topic-suggestion logic embedded in parser.html.
// Run: node tools/test-announce-scoring.js
const fs = require('fs');
const path = require('path');
const html = fs.readFileSync(path.join(__dirname, '..', 'app/src/main/html_sources/parser.html'), 'utf8');

function extract(startMarker, endMarker) {
  const a = html.indexOf(startMarker);
  const b = html.indexOf(endMarker, a);
  if (a < 0 || b < 0) throw new Error('markers not found: ' + startMarker);
  return html.slice(a, b + endMarker.length);
}
// GENRE_MAP is defined earlier in parser.html; annBookGenres uses it.
function extractObject(startMarker) {
  const a = html.indexOf(startMarker);
  let depth = 0;
  for (let i = html.indexOf('{', a); i < html.length; i++) {
    if (html[i] === '{') depth++;
    else if (html[i] === '}' && --depth === 0) return html.slice(a, i + 2);
  }
  throw new Error('object not closed: ' + startMarker);
}
const genreMap = extractObject('const GENRE_MAP = {');
const logic = extract('// === ANNOUNCE-LOGIC-START ===', '// === ANNOUNCE-LOGIC-END ===');
const vm = require('vm');
const api = vm.runInNewContext(genreMap + '\n' + logic + '\n;({ ANN_KNOWN_TOPICS, annBookGenres, annNormalizeGenre, suggestAnnouncementTopic })');
const ANN_KNOWN_TOPICS = api.ANN_KNOWN_TOPICS;
const annBookGenres = api.annBookGenres;
const annNormalizeGenre = api.annNormalizeGenre;
const suggestAnnouncementTopic = api.suggestAnnouncementTopic;

let failed = 0;
function check(name, actual, expected) {
  const ok = actual === expected;
  console.log((ok ? 'OK  ' : 'FAIL') + ' ' + name + ' -> ' + actual + (ok ? '' : ' (expected ' + expected + ')'));
  if (!ok) failed++;
}
function suggest(books, remembered) {
  const genres = annBookGenres(books);
  const text = books.map(b => [b.title, b.series, b.annotation].join(' ')).join(' ');
  const s = suggestAnnouncementTopic(ANN_KNOWN_TOPICS, genres, text, remembered || '');
  return s ? s.topic.id : null;
}

check('попаданцы -> Круто вы попали!',
  suggest([{ genre: 'Попаданцы, Альтернативная история', title: 'Тест', series: '', annotation: 'герой попал в прошлое' }]), '217941');
check('литрпг -> ЛитРПГ тема',
  suggest([{ genre: 'ЛитРПГ/РеалРПГ', title: 'Тест', series: '', annotation: 'игровой мир, прокачка' }]), '47830');
check('фэнтези -> Книги в жанре фэнтези',
  suggest([{ genre: 'Фэнтези', title: 'Тест', series: '', annotation: 'маг и дракон' }]), '75765');
check('постапокалипсис+выживание -> Выживание',
  suggest([{ genre: 'Постапокалипсис', title: 'Остаться в живых', series: '', annotation: 'выживание после катастрофы' }]), '1102008');
check('космос -> Космическая фантастика',
  suggest([{ genre: 'Космическая фантастика', title: 'Тест', series: '', annotation: 'звездолёт' }]), '8312');
check('FB2 code sf_litrpg -> ЛитРПГ тема',
  suggest([{ genre: '', genreCode: 'sf_litrpg', title: 'Тест', series: '', annotation: '' }]), '47830');
check('remembered series choice wins',
  suggest([{ genre: 'Фэнтези', title: 'Тест', series: 'Серия', annotation: '' }], '217941'), '217941');
check('parent genre removed when child present',
  annBookGenres([{ genre: 'Фантастика, Попаданцы' }]).join(','), 'Попаданцы');
check('alias normalized',
  annNormalizeGenre('альтернативка'), 'Альтернативная история');

if (failed) { console.error(failed + ' test(s) failed'); process.exit(1); }
console.log('All announcement scoring tests passed');
