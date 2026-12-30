package com.bookparser.app.web

import android.util.Log
import android.webkit.WebView
import com.bookparser.app.AppLogger
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlin.coroutines.resume
import com.bookparser.app.processing.BookMetadata
import com.bookparser.app.parser.GenreMapping
import org.json.JSONArray

class WebDomAutomation(private val webView: WebView) {

    companion object {
        private const val TAG = "WebDomAutomation"
    }

    suspend fun extractAuthKey(): String? = suspendCancellableCoroutine { continuation ->
        webView.evaluateJavascript(
            """(function() {
                var input = document.querySelector('input[name="auth_key"]');
                return input ? input.value : null;
            })();"""
        ) { result ->
            if (continuation.isActive) continuation.resume(result?.trim('"'))
        }
    }

    /**
     * Диагностика: логирует все поля шаблона и file input-ы
     */
    suspend fun diagnoseForm(): String = suspendCancellableCoroutine { continuation ->
        webView.evaluateJavascript(
            """(function() {
                var result = [];
                var fields = document.querySelectorAll('[name^="forum-template-field"]');
                fields.forEach(function(el) {
                    result.push(el.tagName + ' name=' + el.name + ' id=' + el.id + ' type=' + (el.type||''));
                });
                var dfrms = document.querySelectorAll('div.dfrms');
                dfrms.forEach(function(d, i) {
                    var inp = d.querySelector('input[type="file"]');
                    result.push('dfrms['+i+'] text=' + d.innerText.substring(0,50).replace(/\n/g,' ') + ' hasFileInput=' + !!inp);
                });
                ['ed-0','ed-1'].forEach(function(id) {
                    var el = document.getElementById(id);
                    result.push('id=' + id + ' found=' + !!el + (el ? ' tag=' + el.tagName : ''));
                });
                return JSON.stringify(result);
            })();"""
        ) { result ->
            if (continuation.isActive) continuation.resume(result ?: "null")
        }
    }

    /**
     * Заполняет поля формы по name-атрибуту (надёжнее чем по id).
     * Раскладка полей (из topicCreator.ts):
     *   [0] авторы, [1] название, [2] серия выкладываемая, [3] жанры (чекбоксы),
     *   [4] год, [5] издательство, [6] аннотация, [7] инфо об авторе (не заполняем),
     *   [8] качество, [9] страниц, [10] формат, [11] язык,
     *   [12] ссылка в сети, [13] скачивания, [14] оригинальный пост, [15] автор релиза
     */
    suspend fun fillForm(metadata: BookMetadata, authKey: String): Boolean =
        suspendCancellableCoroutine { continuation ->

        val genreValues = metadata.genres.take(3).mapNotNull { GenreMapping.genreToValue[it] }


        val js = """
            (function() {
                var log = [];
                try {
                    function setByName(name, v) {
                        var el = document.querySelector('[name="' + name + '"]');
                        if (el) {
                            el.value = v;
                            el.dispatchEvent(new Event('input', { bubbles: true }));
                            el.dispatchEvent(new Event('change', { bubbles: true }));
                            log.push('OK:' + name + '=[' + v + ']');
                        } else {
                            log.push('MISS:' + name);
                        }
                    }

                    setByName('forum-template-field[0]', '${metadata.authors.joinToString(", ").escapeJs()}');
                    setByName('forum-template-field[1]', '${metadata.title.escapeJs()}');
                    // setByName('forum-template-field[2]', '${metadata.seriesBooks?.escapeJs() ?: ""}');

                    var selectedGenres = ${JSONArray(genreValues)};
                    var genreCbs = document.querySelectorAll('input[name="forum-template-field[3][]"]');
                    var sampleVals = [];
                    for (var gi = 0; gi < Math.min(5, genreCbs.length); gi++) {
                        sampleVals.push(genreCbs[gi].value);
                    }
                    log.push('genres_cbs:' + genreCbs.length + ' need:' + JSON.stringify(selectedGenres) + ' sample_vals:' + JSON.stringify(sampleVals));
                    var matched = 0;
                    genreCbs.forEach(function(cb) {
                        var shouldCheck = selectedGenres.includes(cb.value);
                        if (shouldCheck) matched++;
                        cb.checked = shouldCheck;
                        cb.dispatchEvent(new Event('change', { bubbles: true }));
                    });
                    log.push('genres_matched:' + matched + '/' + selectedGenres.length);

                    setByName('forum-template-field[4]', '${metadata.publishYear?.escapeJs() ?: ""}');
                    // Removed extra unsupported fields that map to wrong inputs and cause "ru" series bugs
                    // setByName('forum-template-field[5]', ...);
                    setByName('forum-template-field[6]', '${metadata.annotation?.escapeJs() ?: ""}');
                    // setByName('forum-template-field[8]', ...);
                    // setByName('forum-template-field[9]', ...);
                    // setByName('forum-template-field[10]', ...);
                    // setByName('forum-template-field[11]', '');  <-- This was causing the "ru" bug!
                    // setByName('forum-template-field[12]', ...);
                    setByName('forum-template-field[13]', '${metadata.downloads ?: ""}');
                    setByName('forum-template-field[14]', '${metadata.originalPostUrl?.escapeJs() ?: ""}');
                    setByName('forum-template-field[15]', '${metadata.uploader?.escapeJs() ?: ""}');

                    function setCheckbox(name, checked) {
                        var cb = document.querySelector('input[name="' + name + '"]');
                        if (cb) { cb.checked = checked; cb.dispatchEvent(new Event('change', { bubbles: true })); log.push('CB:' + name + '=' + checked); }
                        else { log.push('CB_MISS:' + name); }
                    }
                    setCheckbox('enableemo', ${metadata.enableSmilies});
                    setCheckbox('enablesig', ${metadata.enableSignature});
                    setCheckbox('enableemail', ${metadata.enableEmailNotification});

                    return 'SUCCESS|' + log.join(';');
                } catch (e) {
                    return 'ERROR:' + e.message + '|' + log.join(';');
                }
            })();
        """.trimIndent()

        webView.evaluateJavascript(js) { result ->
            if (continuation.isActive) continuation.resume(result?.contains("SUCCESS") == true)
        }
    }

    /**
     * Вставляет BB-код в текстовое поле поста.
     * На 4PDA act=zfw поле Post скрыто — видимый редактор это TinyMCE iframe (ed-0_ifr)
     * или скрытая textarea. Пишем в оба варианта.
     */
    suspend fun fillBbCode(bbCode: String): Boolean = suspendCancellableCoroutine { continuation ->
        val escaped = bbCode.escapeJs()
        webView.evaluateJavascript(
            """(function() {
                var log = [];
                var text = '$escaped';

                // Вариант 1: textarea с именем Post/post (стандартный BB-режим)
                var ta = document.querySelector('textarea[name="Post"]')
                    || document.querySelector('textarea[name="post"]')
                    || document.getElementById('ed-0')
                    || document.getElementById('ed-1');

                if (ta) {
                    ta.value = text;
                    ta.dispatchEvent(new Event('input', { bubbles: true }));
                    ta.dispatchEvent(new Event('change', { bubbles: true }));
                    try { if (typeof updateRTE === 'function') updateRTE(ta.id); } catch(e) {}
                    log.push('textarea:' + ta.name + '/' + ta.id);
                }

                // Вариант 2: TinyMCE iframe (по id или любой iframe в форме REPLIER)
                var ifr = document.getElementById('ed-0_ifr')
                    || document.getElementById('ed-1_ifr');
                if (!ifr) {
                    var form = document.querySelector('form[name="REPLIER"]') || document.querySelector('form');
                    if (form) {
                        ifr = form.querySelector('iframe');
                    }
                }
                if (!ifr) {
                    // Последняя попытка: любой iframe на странице
                    var allIframes = document.querySelectorAll('iframe');
                    for (var i = 0; i < allIframes.length; i++) {
                        try {
                            if (allIframes[i].contentDocument && allIframes[i].contentDocument.body) {
                                ifr = allIframes[i];
                                break;
                            }
                        } catch(e) {}
                    }
                }
                if (ifr) {
                    try {
                        var body = ifr.contentDocument ? ifr.contentDocument.body : null;
                        if (body) {
                            body.innerHTML = text.replace(/\n/g, '<br>');
                            log.push('iframe:' + (ifr.id || 'no-id'));
                        }
                    } catch(e) {
                        log.push('iframe_error:' + e.message);
                    }
                }

                // Вариант 3: contenteditable div
                var ce = document.querySelector('[contenteditable="true"]:not([class*="template"])');
                if (ce) {
                    ce.innerText = text;
                    ce.dispatchEvent(new Event('input', { bubbles: true }));
                    log.push('contenteditable:' + ce.id);
                }

                // Вариант 4: если ничего не нашли — создаём скрытую textarea Post в форме
                if (log.length === 0) {
                    var form = document.querySelector('form[name="REPLIER"]') || document.querySelector('form');
                    if (form) {
                        var newTa = document.createElement('textarea');
                        newTa.name = 'Post';
                        newTa.style.display = 'none';
                        newTa.value = text;
                        form.appendChild(newTa);
                        log.push('created_hidden_textarea');
                    }
                }

                if (log.length === 0) {
                    var allTa = Array.from(document.querySelectorAll('textarea')).map(function(t){ return t.name+'/'+t.id; });
                    var allIframes = Array.from(document.querySelectorAll('iframe')).map(function(f){ return f.id+'/'+f.name; });
                    var allCE = Array.from(document.querySelectorAll('[contenteditable]')).map(function(e){ return e.tagName+'/'+e.id+'/'+e.className.substring(0,30); });
                    return 'NOT_FOUND|ta:' + JSON.stringify(allTa) + '|iframes:' + JSON.stringify(allIframes) + '|ce:' + JSON.stringify(allCE);
                }

                return 'OK|' + log.join(';');
            })();"""
        ) { result ->
            if (continuation.isActive) continuation.resume(result?.contains("OK") == true)
        }
    }

    /**
     * Дописывает BB-код в конец существующего текста поста (правка первого
     * поста при продолжении серии). Существующий текст не затирается.
     */
    suspend fun appendBbCode(bbCode: String): Boolean = suspendCancellableCoroutine { continuation ->
        val escaped = bbCode.escapeJs()
        webView.evaluateJavascript(
            """(function() {
                var text = '$escaped';
                var ta = document.querySelector('textarea[name="Post"]')
                    || document.querySelector('textarea[name="post"]')
                    || document.getElementById('ed-0')
                    || document.getElementById('ed-1');
                if (ta) {
                    if (ta.value.indexOf(text.substring(0, 60)) === -1) {
                        ta.value = ta.value.replace(/\s+$/, '') + '\n\n' + text;
                    }
                    ta.dispatchEvent(new Event('input', { bubbles: true }));
                    ta.dispatchEvent(new Event('change', { bubbles: true }));
                    try { if (typeof updateRTE === 'function') updateRTE(ta.id); } catch(e) {}
                    return 'OK|textarea';
                }
                var ifr = document.getElementById('ed-0_ifr') || document.getElementById('ed-1_ifr');
                if (ifr && ifr.contentDocument && ifr.contentDocument.body) {
                    var body = ifr.contentDocument.body;
                    body.innerHTML = body.innerHTML + '<br><br>' + text.replace(/\n/g, '<br>');
                    return 'OK|iframe';
                }
                return 'NOT_FOUND';
            })();"""
        ) { result ->
            if (continuation.isActive) continuation.resume(result?.contains("OK") == true)
        }
    }

    /**
     * Вставляет продолжение серии в нужные места первого поста:
     * обновляет диапазон в синем заголовке (1-5 -> 1-6) и добавляет
     * аннотацию новой книги в конец спойлера «Аннотация».
     * Обложка и файл книги прикрепляются отдельно через блок «Файлы».
     */
    suspend fun insertContinuation(series: String, num: String, annotation: String, title: String = ""): Boolean =
        suspendCancellableCoroutine { continuation ->
            val escSeries = series.escapeJs()
            val escNum = num.escapeJs()
            val escAnnot = annotation.escapeJs()
            val escTitle = title.escapeJs()
            webView.evaluateJavascript(
                """(function() {
                    var series = '$escSeries';
                    var num = '$escNum';
                    var annot = '$escAnnot';
                    var bookTitle = '$escTitle';
                    // Без дублей «серия + номер» в заголовках: название
                    // «Арт 4» при серии «Арт» №4 не должно давать «Арт 4 Арт 4».
                    var normKey = function(s) {
                        return String(s || '').toLowerCase().replace(/ё/g, 'е')
                            .replace(/[^a-zа-я0-9]+/gi, ' ').replace(/\s+/g, ' ').trim();
                    };
                    var seriesClean = String(series || '').replace(/\s+/g, ' ').trim();
                    if (seriesClean && num && normKey(seriesClean).endsWith(' ' + normKey(num))) {
                        seriesClean = seriesClean.replace(/[\s\-—–.:]*\S+\s*$/, '').trim();
                    }
                    var collapseRepeat = function(text) {
                        var out = String(text || '').replace(/\s+/g, ' ').trim();
                        var frag = normKey(seriesClean + ' ' + num);
                        if (!out || !frag) return out;
                        var fragWords = frag.split(' ');
                        var changed = true;
                        while (changed) {
                            changed = false;
                            var tokens = out.split(' ');
                            var norms = tokens.map(function(t) { return normKey(t); });
                            for (var i = 0; i + fragWords.length * 2 <= tokens.length; i++) {
                                var first = norms.slice(i, i + fragWords.length).join(' ');
                                var second = norms.slice(i + fragWords.length, i + fragWords.length * 2).join(' ');
                                if (first === frag && second === frag) {
                                    tokens.splice(i + fragWords.length, fragWords.length);
                                    out = tokens.join(' ').replace(/\s+([.,:;])/g, function(m, p) { return p; }).replace(/[\s.,:;]+$/, '').trim();
                                    changed = true;
                                    break;
                                }
                            }
                        }
                        return out;
                    };
                    var seriesNumTitle = function(title) {
                        var t = String(title || '').replace(/\s+/g, ' ').trim();
                        var frag = seriesClean ? seriesClean + (num ? ' ' + num : '') : '';
                        if (!seriesClean) return collapseRepeat(t);
                        if (!t) return frag;
                        var tn = normKey(t), fn = normKey(frag), sn = normKey(seriesClean);
                        if (tn === fn || (' ' + tn + ' ').indexOf(' ' + fn + ' ') !== -1) return collapseRepeat(t);
                        var hasSeries = tn === sn || (' ' + tn + ' ').indexOf(' ' + sn + ' ') !== -1
                            || tn.indexOf(sn + ' ') === 0 || tn.endsWith(' ' + sn);
                        if (hasSeries) {
                            if (num && (' ' + tn + ' ').indexOf(' ' + normKey(num) + ' ') === -1) {
                                return collapseRepeat(t + ' ' + num);
                            }
                            return collapseRepeat(t);
                        }
                        return collapseRepeat(frag + '. ' + t);
                    };
                    // Диапазон в названии с проверкой уже стоящего номера:
                    // «Арт 1» + 4-я книга даёт «Арт 1-4», а не «Арт 1 1-4»;
                    // «Арт 1-3» обновляется до «Арт 1-4», повторный одинаковый
                    // диапазон не дублируется, уже возникшая ошибка
                    // «Арт 1 1-4» схлопывается. Номер проверяем только после
                    // названия серии, чужой номер (год и т.п.) не трогаем.
                    var escRe = function(s) {
                        return String(s).replace(/[.*+?^${'$'}()|[\]\\]/g, '\\$&');
                    };
                    var updateRangeTitle = function(text, numInt) {
                        var out = String(text || '').replace(/\s+$/, '');
                        if (!out || isNaN(numInt)) return out;
                        var makeRange = function(a, b) {
                            var lo = Math.min(a, b), hi = Math.max(a, b);
                            return lo === hi ? String(lo) : lo + '-' + hi;
                        };
                        if (seriesClean) {
                            var pat = seriesClean.split(/\s+/).map(escRe).join('\\s+');
                            var re = new RegExp('(' + pat + ')(\\s+)(\\d+)(?:\\s*-\\s*(\\d+))?(\\s+\\d+(?:\\s*-\\s*\\d+)?)?(?=$|[\\s.,:;)\\]])', 'i');
                            var done = false;
                            out = out.replace(re, function(m, s, sp, aStr, bStr, dup) {
                                var a = parseInt(aStr, 10);
                                var b = bStr ? parseInt(bStr, 10) : a;
                                // Похоже на нумерацию серии, а не на год:
                                // начало не дальше пары книг от новой.
                                if (a > numInt + 5 || b > numInt + 5) return m;
                                done = true;
                                return s + sp + makeRange(Math.min(a, numInt), Math.max(b, numInt));
                            });
                            if (done) return out;
                            // Серия в названии есть, номера нет — дописать диапазон.
                            // Если после серии уже стоит чужой номер («Война 1812»),
                            // сюда не вставляем — диапазон уйдёт в конец названия.
                            var reSeries = new RegExp('(' + pat + ')(?=$|[\\s.,:;)\\]])', 'i');
                            var reSeriesNum = new RegExp(pat + '\\s+\\d', 'i');
                            if (reSeries.test(out) && !reSeriesNum.test(out)) {
                                if (numInt <= 1) return out;
                                return out.replace(reSeries, function(m, s) {
                                    return s + ' ' + makeRange(1, numInt);
                                });
                            }
                        }
                        // Серии в названии нет, но диапазон уже стоит — обновить его
                        if (/\d+\s*-\s*\d+/.test(out)) {
                            return out.replace(/(\d+)\s*-\s*(\d+)(\s+\d+(?:\s*-\s*\d+)?)?/,
                                function(m, aStr, bStr) {
                                    var a = parseInt(aStr, 10), b = parseInt(bStr, 10);
                                    if (a > numInt + 5 || b > numInt + 5) return m;
                                    return makeRange(Math.min(a, numInt), Math.max(b, numInt));
                                });
                        }
                        // Ни серии, ни диапазона — как раньше, «1-N» в конец
                        return numInt > 1 ? out + ' 1-' + numInt : out;
                    };
                    var ta = document.querySelector('textarea[name="Post"]')
                        || document.querySelector('textarea[name="post"]')
                        || document.getElementById('ed-0')
                        || document.getElementById('ed-1');
                    if (!ta) {
                        var tas = document.querySelectorAll('textarea');
                        var best = null;
                        for (var i = 0; i < tas.length; i++) {
                            if (!best || tas[i].value.length > best.value.length) best = tas[i];
                        }
                        ta = best;
                    }
                    if (!ta) return 'NOT_FOUND';
                    var text = ta.value;
                    var numInt = parseInt(num, 10);
                    if (!isNaN(numInt)) {
                        // Синий заголовок: номер/диапазон после серии проверяем
                        // и обновляем, а не дописываем рядом («Арт 1» + 4-я
                        // книга = «Арт 1-4», не «Арт 1 1-4»).
                        text = text.replace(/(\[color=blue\](?:\[b\])?)([^\[\n]+?)((?:\[\/b\])?\[\/color\])/i,
                            function(m, a, t, c) {
                                if (/скачать/i.test(t)) return m;
                                return a + collapseRepeat(updateRangeTitle(t, numInt)) + c;
                            });
                        // Название темы, если поле есть в форме правки
                        var titleInputs = document.querySelectorAll('input[type="text"]');
                        for (var ti = 0; ti < titleInputs.length; ti++) {
                            var inp = titleInputs[ti];
                            var nm = (inp.name || '') + ' ' + (inp.id || '');
                            if (/desc/i.test(nm)) continue;
                            if (!/(^|\s)(topic_?title|title)(\s|$)/i.test(nm)) continue;
                            if (inp.value.trim()) {
                                inp.value = collapseRepeat(updateRangeTitle(inp.value, numInt));
                            }
                        }
                    }
                    // Перечень книг под заголовком: «1-3. Осада», «4. ...» — дописать книгу
                    if (num && bookTitle && !isNaN(numInt)) {
                        var lines = text.split('\n');
                        var lastIdx = -1;
                        var already = false;
                        for (var li = 0; li < lines.length; li++) {
                            if (/\[spoiler=Обложка/i.test(lines[li])) break;
                            var lm = lines[li].match(/^\s*(\d+)(?:\s*-\s*(\d+))?\.\s+(.+)$/);
                            if (lm) {
                                lastIdx = li;
                                if (parseInt(lm[2] || lm[1], 10) >= numInt) already = true;
                            }
                        }
                        if (lastIdx !== -1 && !already) {
                            lines.splice(lastIdx + 1, 0, num + '. ' + bookTitle);
                            text = lines.join('\n');
                        }
                    }
                    // Серия одним пакетом: строка «Содержание: 1. ... 2. ...» — дописать книгу
                    if (num && annot) {
                        text = text.replace(/(Содержание:[^\n\[]*)/, function(m) {
                            return m.indexOf(num + '.') !== -1 ? m : m.replace(/\s+$/, '') + ' ' + num + '. ' + (bookTitle || series);
                        });
                    }
                    // Ссылки и вводные фразы «Первый том здесь: <ссылка>»,
                    // «Первая книга здесь: <ссылка>», «Читать на
                    // Author.Today» вырезаем на уровне фразы, а не всей
                    // строки: аннотация часто идёт одной строкой, и фильтр
                    // по строкам сносил бы её целиком либо оставлял фразу
                    // без ссылки. Зеркально annCleanAnnotation в parser.html:
                    // фраза со ссылкой следом — где угодно, остаток без
                    // ссылки — только с разделителем после «здесь/тут»,
                    // обычный текст («читать здесь нельзя») не трогаем.
                    var ordRe = '(?:первый|первая|первое|первого|первой|первую|\\d+\\s*[-–—]\\s*(?:й|я|е|ю)|1\\s*[-–—]?\\s*(?:й|я)|предыдущий|предыдущая|второй|вторая|следующий|следующая|предыдущие|первые|все)';
                    var nounRe = '(?:том(?:а|ы|ов)?|книг(?:а|и|у|е)?|част(?:ь|и|ей)?)';
                    var introRe = '(?:' + ordRe + '\\s+' + nounRe + '(?:\\s+(?:серии|цикла))?|(?:книга|том|часть)\\s*\\d+(?!\\d)|(?:часть|книга|том)\\s+(?:первая|первый|первое|вторая|второй|следующая|следующий|предыдущая|предыдущий)|начало\\s+(?:серии|цикла)|весь\\s+цикл|вся\\s+серия|продолжение)';
                    var hereRe = '(?:здесь|тут|по\\s+(?:этой\\s+)?ссылке|на\\s+\\S+)';
                    var fillerRe = '(?:\\s+(?:доступен|доступна|доступно|доступны|лежит|находится|можно\\s+(?:(?:про)?читать|найти|скачать|взять)|читать))?';
                    var linkRe = '(?:\\[url[^\\]]*\\][\\s\\S]*?\\[\\/url\\]|https?:\\/\\/\\S+|www\\.\\S+|[a-z0-9-]+\\.(?:ru|com|net|org|info|su|ua|by|kz|today|site|online|is|me|cc|top|pro|club|xyz)(?:\\/\\S*)?|ссылка(?![а-яё]))';
                    var phraseRe = '(?:' + introRe + fillerRe + '(?:\\s+' + hereRe + ')?|(?:читать|скачать)(?:\\s+' + introRe + ')?\\s+(?:можно\\s+)?' + hereRe + '|(?:читать|скачать)\\s+' + introRe + '|ссылка(?:\\s+на\\s+(?:' + introRe + '|книгу))?|начать\\s+с\\s+(?:первого\\s+тома|первой\\s+книги|первой\\s+части|начала\\s+(?:серии|цикла)))';
                    var annotClean = annot ? annot.trim()
                        .replace(new RegExp('[(\\[]?\\s*' + phraseRe + '\\s*[:.\\-—]?\\s*' + linkRe + '(?:\\s*[)\\]]|\\.(?=\\s|$))?', 'gi'), ' ')
                        .replace(/\[url[^\]]*\][\s\S]*?\[\/url\]/gi, '')
                        .replace(/\(\s*(?:https?:\/\/\S+|www\.\S+)\s*\)/gi, '')
                        .replace(/\[\s*(?:https?:\/\/\S+|www\.\S+)\s*\]/gi, '')
                        .replace(/\b[\w.+-]+@[\w-]+(?:\.[\w-]+)+\b/gi, '')
                        .replace(/https?:\/\/\S+/gi, '')
                        .replace(/\bwww\.\S+/gi, '')
                        .replace(/\b[a-z0-9-]+\.(ru|com|net|org|info|su|ua|by|kz|today|site|online|is|me|cc|top|pro|club|xyz)(\/\S*)?/gi, '')
                        .replace(new RegExp('(^|[\\n.!?]\\s*)[(\\[]?\\s*(?:' + introRe + fillerRe + '\\s+(?:здесь|тут|по\\s+(?:этой\\s+)?ссылке)|(?:читать|скачать)(?:\\s+' + introRe + ')?\\s+(?:можно\\s+)?(?:здесь|тут|по\\s+(?:этой\\s+)?ссылке)|(?:читать|скачать)\\s+на(?=\\s*(?:[:.\\-—\\n]|$))|ссылка\\s+на\\s+(?:' + introRe + '|книгу))\\s*(?:[:.\\-—]|\\n|$)[)\\]]?\\s*', 'gim'), '$1')
                        .replace(/\(\s*\)|\[\s*\]/g, '')
                        .replace(/[ \t]{2,}/g, ' ')
                        .replace(/\s+([.,!?;:])/g, '$1')
                        .replace(/\n{3,}/g, '\n\n')
                        .replace(/^[\s:.\-—]+/, '')
                        .trim() : '';
                    var stripLinks = function(s) {
                        return s.replace(/\[url[^\]]*\][\s\S]*?\[\/url\]/gi, '')
                            .replace(/https?:\/\/\S+/gi, '')
                            .replace(/\bwww\.\S+/gi, '')
                            .replace(/\b[a-z0-9-]+\.(ru|com|net|org|info|su|ua|by|kz|today|site|online|is|me|cc|top|pro|club|xyz)(\/\S*)?/gi, '');
                    };
                    var norm = function(s) { return stripLinks(s).toLowerCase().replace(/[^a-zа-яё0-9]+/gi, ' ').trim(); };
                    var annotNorm = norm(annotClean);
                    var textNorm = norm(text);
                    var annotSame = annotClean && (
                        textNorm.indexOf(annotNorm.substring(0, 100)) !== -1
                        || (annotNorm.length > 200 && textNorm.indexOf(annotNorm.substring(100, 220)) !== -1)
                    );
                    if (annotClean && !annotSame && text.indexOf('Содержание:') === -1) {
                        // «Арт 4. Арт 4» не будет: название уже содержит серию с номером
                        var head = seriesNumTitle(bookTitle) || num;
                        var block = '\n\n' + head + '\n' + annotClean + '\n';
                        var m = text.match(/\[spoiler=Аннотаци[^\]]*\]/i);
                        var done = false;
                        if (m) {
                            var start = m.index + m[0].length;
                            var close = text.indexOf('[/spoiler]', start);
                            if (close !== -1) {
                                text = text.slice(0, close).replace(/\s+$/, '') + block + text.slice(close);
                                done = true;
                            }
                        }
                        if (!done) {
                            var author = text.indexOf('[spoiler=Об авторе]');
                            if (author !== -1) {
                                text = text.slice(0, author) + '[spoiler=Аннотация:]' + block + '[/spoiler]\n' + text.slice(author);
                            } else {
                                text = text.replace(/\s+$/, '') + '\n\n[spoiler=Аннотация:]' + block + '[/spoiler]';
                            }
                        }
                    }
                    if (num) {
                        var reason = document.querySelector('input[name*="reason" i]')
                            || document.querySelector('input[name*="edit" i][type="text"]');
                        if (reason) reason.value = num + ' книга';
                    }
                    ta.value = text;
                    ta.dispatchEvent(new Event('input', { bubbles: true }));
                    ta.dispatchEvent(new Event('change', { bubbles: true }));
                    try { if (typeof updateRTE === 'function') updateRTE(ta.id); } catch(e) {}
                    return 'OK';
                })();"""
            ) { result ->
                if (continuation.isActive) continuation.resume(result?.contains("OK") == true)
            }
        }

    /** Нажимает кнопку «ЗАГРУЗИТЬ» в блоке файлов формы правки. */
    suspend fun clickUploadButton(): Boolean = suspendCancellableCoroutine { continuation ->
        webView.evaluateJavascript(
            """(function() {
                var els = document.querySelectorAll('button, input[type="submit"], input[type="button"], a');
                for (var i = 0; i < els.length; i++) {
                    var t = (els[i].innerText || els[i].value || '').trim().toUpperCase();
                    if (t === 'ЗАГРУЗИТЬ') { els[i].click(); return 'OK'; }
                }
                return 'NOT_FOUND';
            })();"""
        ) { result ->
            if (continuation.isActive) continuation.resume(result?.contains("OK") == true)
        }
    }

    /** Проверяет, появились ли файлы в списке вложений формы (авто-загрузка по change). */
    suspend fun filesAlreadyUploaded(names: List<String>): Boolean =
        suspendCancellableCoroutine { continuation ->
            val namesJs = names.joinToString(",") { "'" + it.escapeJs() + "'" }
            webView.evaluateJavascript(
                """(function() {
                    var names = [$namesJs];
                    if (!names.length) return 'NO';
                    var btns = document.querySelectorAll('button, a, input[type="button"]');
                    for (var n = 0; n < names.length; n++) {
                        var found = false;
                        for (var i = 0; i < btns.length; i++) {
                            var b = btns[i];
                            var label = (b.getAttribute('title') || '') + ' ' + (b.getAttribute('aria-label') || '') + ' ' + (b.textContent || b.value || '');
                            if (!/вставить/i.test(label) && label.indexOf('✚') === -1) continue;
                            var node = b;
                            for (var d = 0; d < 6 && node; d++) {
                                if ((node.textContent || '').indexOf(names[n]) !== -1) { found = true; break; }
                                node = node.parentElement;
                            }
                            if (found) break;
                        }
                        if (!found) return 'NO';
                    }
                    return 'YES';
                })();"""
            ) { result ->
                if (continuation.isActive) continuation.resume(result?.contains("YES") == true)
            }
        }

    /**
     * После загрузки файлов вставляет теги attachment: обложки — в конец
     * спойлера «Обложка», файлы книг — в конец hide «Скачать:» (если он есть).
     * ID вложений ищет в DOM списка файлов по именам файлов.
     */
    suspend fun insertAttachmentTags(coverNames: List<String>, bookNames: List<String>): Int =
        suspendCancellableCoroutine { continuation ->
            val coversJs = coverNames.joinToString(",") { "'" + it.escapeJs() + "'" }
            val booksJs = bookNames.joinToString(",") { "'" + it.escapeJs() + "'" }
            webView.evaluateJavascript(
                """(function() {
                    var coverNames = [$coversJs];
                    var bookNames = [$booksJs];
                    var ta = document.querySelector('textarea[name="Post"]')
                        || document.querySelector('textarea[name="post"]');
                    if (!ta) {
                        var tas = document.querySelectorAll('textarea');
                        var best = null;
                        for (var i = 0; i < tas.length; i++) {
                            if (!best || tas[i].value.length > best.value.length) best = tas[i];
                        }
                        ta = best;
                    }
                    if (!ta) return '0';
                    function findInsertButton(name) {
                        var btns = document.querySelectorAll('button, a, input[type="button"]');
                        var best = null, bestLen = 1e9;
                        for (var i = 0; i < btns.length; i++) {
                            var b = btns[i];
                            var label = (b.getAttribute('title') || '') + ' ' + (b.getAttribute('aria-label') || '') + ' ' + (b.textContent || b.value || '');
                            if (!/вставить/i.test(label) && label.indexOf('✚') === -1 && label.trim() !== '+') continue;
                            var node = b;
                            for (var d = 0; d < 6 && node; d++) {
                                var t = node.textContent || '';
                                if (t.indexOf(name) !== -1 && t.length < bestLen) { best = b; bestLen = t.length; break; }
                                node = node.parentElement;
                            }
                        }
                        return best;
                    }
                    var text = ta.value;
                    var inserted = 0;
                    text = text.replace(/\[attachment="?\d+:[^"\]]+\.(jpg|jpeg|png|webp)"?\]/gi, function(m, ext, offset) {
                        var before = text.slice(0, offset).toLowerCase();
                        return before.lastIndexOf('скачать') > before.lastIndexOf('[spoiler=обложка') ? '' : m;
                    });
                    // Форум сокращает длинное имя в теге: Barchuk...sya.fb2.zip
                    // Схлопнуть уже наплодившиеся одинаковые теги
                    var seenTags = {};
                    text = text.replace(/\[attachment="?\d+:[^"\]]+"?\]/g, function(m) {
                        if (seenTags[m]) return '';
                        seenTags[m] = 1;
                        return m;
                    });
                    ta.value = text;
                    function tagNames() {
                        var out = [], re = /\[attachment="?\d+:([^"\]]+)"?\]/g, m;
                        while ((m = re.exec(ta.value)) !== null) out.push(m[1]);
                        return out;
                    }
                    function alreadyIn(name) {
                        // Форум сокращает длинное имя как «Barchuk...sya.fb2.zip»:
                        // сверять надо префикс И суффикс одного тега, а не первые
                        // 12 символов — они у книг одной серии одинаковые.
                        var tags = tagNames();
                        for (var i = 0; i < tags.length; i++) {
                            var tag = tags[i];
                            if (tag === name) return true;
                            var dots = tag.indexOf('...');
                            if (dots === -1) continue;
                            var pre = tag.slice(0, dots), suf = tag.slice(dots + 3);
                            if (pre.length >= 4 && suf.length >= 4
                                && name.indexOf(pre) === 0
                                && name.slice(-suf.length) === suf) return true;
                        }
                        return false;
                    }
                    function insertViaButton(name, pos) {
                        if (alreadyIn(name)) { inserted++; return true; }
                        var btn = findInsertButton(name);
                        if (!btn) return false;
                        var before = tagNames().length;
                        ta.focus();
                        try { ta.setSelectionRange(pos, pos); } catch(e) {}
                        btn.click();
                        if (alreadyIn(name) || tagNames().length > before) { inserted++; return true; }
                        return false;
                    }
                    coverNames.forEach(function(name) {
                        var m = ta.value.match(/\[spoiler=Обложка[^\]]*\]/i);
                        if (!m) return;
                        var close = ta.value.indexOf('[/spoiler]', m.index + m[0].length);
                        if (close === -1) return;
                        insertViaButton(name, close);
                    });
                    bookNames.forEach(function(name) {
                        var hideIdx = ta.value.toLowerCase().indexOf('скачать');
                        if (hideIdx === -1) return;
                        var close = ta.value.indexOf('[/hide]', hideIdx);
                        if (close === -1) return;
                        insertViaButton(name, close);
                    });
                    if (inserted > 0) {
                        var fis = document.querySelectorAll('input[type="file"]');
                        for (var fi = 0; fi < fis.length; fi++) { try { fis[fi].value = ''; } catch(e) {} }
                        ta.dispatchEvent(new Event('input', { bubbles: true }));
                        ta.dispatchEvent(new Event('change', { bubbles: true }));
                    }
                    return String(inserted);
                })();"""
            ) { result ->
                val n = result?.trim('"')?.toIntOrNull() ?: 0
                if (continuation.isActive) continuation.resume(n)
            }
        }

    /** Helper: evaluate JS on main thread and return result via suspendCancellableCoroutine */
    private suspend fun evalJs(js: String): String? = suspendCancellableCoroutine { cont ->
        webView.evaluateJavascript(js) { result ->
            if (cont.isActive) cont.resume(result)
        }
    }

    /**
     * Внедряет base64 как File в DOM-элемент <input type="file" name="FILE_UPLOAD[]">
     */
    suspend fun attachFileToDomInput(
        base64Data: String,
        fileName: String,
        mimeType: String,
        inputIndex: Int = 0,
        dispatchChange: Boolean = true
    ): Boolean {

        val escapedFileName = fileName.escapeJs()
        val escapedMimeType = mimeType.escapeJs()

        // 1. Инжектим base64 по частям, чтобы избежать лимитов WebView (уменьшено до 500k)
        val chunkSize = 500_000
        val chunks = base64Data.chunked(chunkSize)

        evalJs("window.__uploadBase64 = '';")
        for ((i, chunk) in chunks.withIndex()) {
            val escapedChunk = chunk.replace("\\", "\\\\").replace("'", "\\'")
            evalJs("window.__uploadBase64 += '$escapedChunk';")
        }

        // 2. Создаем File из base64 и добавляем его через DataTransfer в input
        val injectJs = """
            (function() {
                try {
                    var b64 = window.__uploadBase64;
                    if (!b64) return 'ERROR:no_base64_data';

                    var raw = atob(b64);
                    var bytes = new Uint8Array(raw.length);
                    for (var i = 0; i < raw.length; i++) bytes[i] = raw.charCodeAt(i);
                    var file = new File([bytes], '$escapedFileName', {type: '$escapedMimeType'});
                    window.__uploadBase64 = null; // очищаем память

                    var fileInputs = document.querySelectorAll('input[type="file"]');
                    if (fileInputs.length === 0) return 'ERROR:no_file_inputs_found';
                    
                    var fileInput = fileInputs[$inputIndex]; 
                    if (!fileInput) {
                        // If index is out of bounds, use the first one
                        fileInput = fileInputs[0];
                    }
                    
                    // Enable multiple files support
                    fileInput.multiple = true;
                    
                    // Используем DataTransfer чтобы подменить FileList
                    var dt = new DataTransfer();
                    // Добавляем уже существующие файлы, если есть
                    if (fileInput.files && fileInput.files.length > 0) {
                        for (var i = 0; i < fileInput.files.length; i++) {
                            if (fileInput.files[i].name === '$escapedFileName') return 'SUCCESS:already:' + fileInput.files.length;
                            dt.items.add(fileInput.files[i]);
                        }
                    }
                    // Добавляем наш новый файл
                    dt.items.add(file);
                    
                    fileInput.files = dt.files;
                    
                    if ($dispatchChange) {
                        // Оповещаем скрипты 4PDA об изменениях
                        fileInput.dispatchEvent(new Event('change', { bubbles: true }));
                    }

                    return 'SUCCESS:' + fileInput.name + ':' + fileInput.files.length;
                } catch(e) {
                    return 'ERROR:' + e.message;
                }
            })();
        """.trimIndent()

        val result = evalJs(injectJs)
        return result?.startsWith("\"SUCCESS") == true || result?.startsWith("SUCCESS") == true
    }

    fun submitPreview() {
        webView.evaluateJavascript(
            "(function(){var b=document.querySelector('input[name=\"preview\"]'); if(b) b.click();})()", null
        )
    }

    fun submitForm() {
        webView.evaluateJavascript(
            "(function(){var b=document.querySelector('input[name=\"submit\"]'); if(b) b.click();})()", null
        )
    }

    private fun String.escapeJs(): String {
        return this.replace("\\", "\\\\")
            .replace("'", "\\'")
            .replace("\"", "\\\"")
            .replace("\n", "\\n")
            .replace("\r", "")
    }
}
