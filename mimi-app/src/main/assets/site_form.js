// Fills in a site's own reply form with what was written in the app, and notes when the site says
// the post went through. The user passes the site's check and sends the form, or the app sends it
// when the site has no check: "mimiReady" says which, and "mimiSend" sends it.
(function (draft) {
    if (window.mimiForm) return;
    window.mimiForm = true;

    var touched = false;
    var TEXT = ['body', 'message', 'comment', 'com'];

    function remember(key, value) {
        try {
            if (value) sessionStorage.setItem(key, value); else sessionStorage.removeItem(key);
        } catch (e) { /* Storage can be switched off. */ }
    }

    function recall(key) {
        try { return sessionStorage.getItem(key); } catch (e) { return null; }
    }

    /** Something was sent. Until the site refuses it, it may have been posted. */
    function trying() {
        window.mimiTried = true;
        window.mimiRefused = window.mimiUnclear = undefined;
    }

    function refused(message) {
        window.mimiTried = false;
        window.mimiRefused = (message || '').trim() || 'no reason given';
    }

    function posted(thread, post) {
        remember('mimiSent', null);
        window.mimiPosted = String(thread || 0) + '/' + String(post);
        remember('mimiPosted', window.mimiPosted);
    }

    // ---- what the site answers

    /** Only the text of what may be part of a page. */
    function words(html) {
        var page = new DOMParser().parseFromString(html, 'text/html');
        return ((page.body && page.body.textContent || page.title || '').replace(/\s+/g, ' ').trim() || page.title).slice(0, 300);
    }

    function numbersIn(address) {
        var found = /\/(?:res|threads?)\/(\d+)[^#]*(?:#[a-z]*(\d+))?/i.exec(address || '');
        return found ? { thread: found[1], post: found[2] } : null;
    }

    function readAnswer(answer) {
        var data = answer;
        if (typeof answer === 'string') {
            try { data = JSON.parse(answer); } catch (e) { data = null; }
            if (!data && readNote(answer)) return;
        }
        remember('mimiSent', null);
        if (!data || typeof data !== 'object') {
            window.mimiUnclear = words(String(answer || ''));
            return;
        }
        var problem = data.error || data.errors || (data.status === 'error' && data.data) || (data.messages && !data.redirect && data.messages[0]);
        if (problem) {
            refused(words(String(problem.message || problem.Reason || data.message || problem)));
            return;
        }
        var link = numbersIn(data.redirect || data.url || data.location) || {};
        // In turn: vichan, jschan, lynxchan and 2ch.
        var post = data.id || data.postId || data.post_id || link.post || (data.status === 'ok' && data.data) || (data.result === 1 && (data.num || data.thread));
        if (/^\d+$/.test(String(post)) && Number(post) > 0) {
            posted(draft.thread || link.thread || post, post);
        } else {
            window.mimiUnclear = words(String(data.message || data.title || data.status || ''));
        }
    }

    /** 4chan answers with a page that has the numbers in a note. */
    function readNote(html) {
        var found = /<!--\s*thread:(\d+),\s*no:(\d+)\s*-->/.exec(html);
        if (found) posted(Number(found[1]) || found[2], found[2]);
        return !!found;
    }

    function isPosting(method, address) {
        if (String(method || 'GET').toUpperCase() !== 'POST') return false;
        var path;
        try { path = new URL(address, location.href).pathname; } catch (e) { return false; }
        return /\/(post\.php|post|posting|modpost|(?:reply|new)thread(?:\.js)?)$/i.test(path);
    }

    var fetchPage = window.fetch;

    /** Only once there is a form, so that browser checks find the page as they left it. */
    function listen() {
        var open = XMLHttpRequest.prototype.open;
        XMLHttpRequest.prototype.open = function (method, address) {
            if (isPosting(method, address)) {
                this.addEventListener('loadstart', trying);
                this.addEventListener('load', function () {
                    var text = this.responseType === '' || this.responseType === 'text';
                    readAnswer(text ? this.responseText : this.response);
                });
                this.addEventListener('error', function () { window.mimiUnclear = ' '; });
            }
            return open.apply(this, arguments);
        };
        if (fetchPage) {
            window.fetch = function (target, options) {
                var result = fetchPage.apply(this, arguments);
                if (isPosting(options && options.method || target && target.method, target && target.url || target)) {
                    trying();
                    result.then(function (answer) { return answer.clone().text(); }).then(readAnswer, function () { window.mimiUnclear = ' '; });
                }
                return result;
            };
        }
    }

    // ---- filling in

    function setValue(field, value) {
        var kind = field instanceof HTMLTextAreaElement ? HTMLTextAreaElement
                : field instanceof HTMLSelectElement ? HTMLSelectElement : HTMLInputElement;
        // Some pages replace the setter on the field itself and then miss changes made this way.
        Object.getOwnPropertyDescriptor(kind.prototype, 'value').set.call(field, value);
        changed(field);
    }

    function changed(field) {
        field.dispatchEvent(new Event('input', { bubbles: true }));
        field.dispatchEvent(new Event('change', { bubbles: true }));
    }

    function fill(form, names, value) {
        if (!value) return;
        for (var i = 0; i < names.length; i++) {
            var field = form.querySelector('[name="' + names[i] + '"]');
            if (!field || field.type === 'hidden') continue;
            if (field.type === 'checkbox') {
                field.checked = field.value === value;
                changed(field);
            } else {
                setValue(field, field.maxLength > 0 ? value.slice(0, field.maxLength) : value);
            }
            return;
        }
    }

    function findText() {
        var fields = [];
        TEXT.forEach(function (name) {
            document.querySelectorAll('form textarea[name="' + name + '"]').forEach(function (field) { fields.push(field); });
        });
        return fields.filter(function (field) { return field.offsetParent; })[0] || fields[0];
    }

    /** Many pages keep their form closed until it is asked for. */
    function show(form, text) {
        for (var part = text; part && part !== document.body; part = part.parentElement) {
            if (getComputedStyle(part).display !== 'none') continue;
            // Back to what such a part normally is, so that tables stay tables.
            part.style.setProperty('display', 'revert', 'important');
            if (getComputedStyle(part).display === 'none') part.style.setProperty('display', 'block', 'important');
        }
        form.scrollIntoView();
        window.addEventListener('touchstart', function () { touched = true; }, { once: true, passive: true });
    }

    /** False when the form has no room for all of them. */
    function attach(form, files) {
        function list(some) {
            var transfer = new DataTransfer();
            some.forEach(function (file) { transfer.items.add(file); });
            return transfer;
        }
        var inputs = Array.prototype.filter.call(form.querySelectorAll('input[type=file]'), function (input) { return !input.disabled; });
        var drop = document.querySelector('.dropzone');
        if (inputs.length) {
            inputs.forEach(function (input, index) {
                var some = input.multiple ? (index ? [] : files) : files.slice(index, index + 1);
                if (!some.length) return;
                input.files = list(some).files;
                changed(input);
            });
            return inputs[0].multiple || inputs.length >= files.length;
        }
        if (drop) drop.dispatchEvent(new DragEvent('drop', { bubbles: true, cancelable: true, dataTransfer: list(files) }));
        return !!drop;
    }

    // ---- sending

    function isShown(part) {
        var box = part.getBoundingClientRect();
        return part.type !== 'hidden' && !!part.offsetParent && box.width > 1 && box.height > 1 && getComputedStyle(part).visibility !== 'hidden';
    }

    /** Whether the page shows something only the user can answer. */
    function asksUser(form) {
        var checks = form.querySelectorAll('[name*=captcha i], [id*=captcha i], [class*=captcha i], [class*=turnstile i], ' +
                'iframe[src*=captcha i], iframe[src*="challenges.cloudflare.com"]');
        return Array.prototype.some.call(checks, isShown) || !form.checkValidity();
    }

    /** Some pages put something of their own in the form, which can take a moment. */
    function isBusy(form) {
        return Array.prototype.some.call(form.querySelectorAll('input[name*=integrity i]'), function (field) { return !field.value; });
    }

    function settle(form, complete, waited) {
        if (!complete) window.mimiNoFiles = true;
        // Checks are often added by scripts a moment later.
        setTimeout(function () {
            // Pictures above the form may have pushed it down in the meantime.
            if (!touched) form.scrollIntoView();
            if (isBusy(form) && (waited || 0) < 5) {
                settle(form, complete, (waited || 0) + 1);
                return;
            }
            window.mimiSend = function () {
                window.mimiSend = function () {};
                var button = form.querySelector('[type=submit][name=post]:not([disabled])') ||
                        form.querySelector('[type=submit]:not([disabled]), button:not([type]):not([disabled])');
                if (button) button.click(); else form.requestSubmit();
            };
            window.mimiReady = complete && !asksUser(form) ? 'send' : 'user';
        }, 1500);
    }

    function start(text) {
        var form = text.form;
        listen();
        show(form, text);
        setValue(text, draft.comment);
        fill(form, ['name'], draft.name);
        fill(form, ['email'], draft.email);
        fill(form, ['subject', 'sub'], draft.subject);
        fill(form, ['password', 'postpassword', 'pwd'], draft.password);
        fill(form, ['flag'], draft.flag);
        if (draft.spoiler) {
            form.querySelectorAll('input[name=spoiler], input[name=spoiler_all]').forEach(function (box) {
                box.checked = true;
                changed(box);
            });
        }
        // A page that sends the form the plain way shows the result as a page of its own.
        form.addEventListener('submit', function () {
            remember('mimiSent', '1');
            trying();
        }, true);
        // Others stay on the page and only jump to the new post.
        window.addEventListener('hashchange', function () {
            var jump = /#\d+$/.test(location.hash) && numbersIn(location.href);
            if (window.mimiTried && !window.mimiPosted && jump) posted(jump.thread, jump.post);
        });
        if (draft.files.length) {
            Promise.all(draft.files.map(function (file) {
                return fetchPage.call(window, file.address).then(function (answer) { return answer.blob(); })
                        .then(function (data) { return new File([data], file.name, { type: file.type }); });
            })).then(function (files) { settle(form, attach(form, files)); }, function () { settle(form, false); });
        } else {
            settle(form, true);
        }
        window.mimiFilled = true;
    }

    var before = recall('mimiPosted');
    if (before) {
        window.mimiPosted = before;
        return;
    }
    if (isPosting('POST', location.href) && readNote(document.documentElement.innerHTML)) return;
    var arrival = window.performance && performance.getEntriesByType && performance.getEntriesByType('navigation')[0];
    // Coming back from an error means nothing was posted, so the form is filled in once more.
    if (arrival && arrival.type === 'back_forward') remember('mimiSent', null);
    if (recall('mimiSent')) {
        remember('mimiSent', null);
        var result = numbersIn(location.href);
        if (result && result.post) {
            posted(result.thread, result.post);
        } else {
            var said = document.querySelector('h1 ~ h2, h2');
            said = (said && said.textContent.trim() || document.title || ' ').slice(0, 300);
            // Still on the address the form was sent to: that is where errors are shown.
            trying();
            if (isPosting('POST', location.href)) refused(said); else window.mimiUnclear = said;
        }
        // Filling it in again could send the same post twice.
        return;
    }
    var tries = 0;
    (function look() {
        var text = findText();
        if (text) start(text); else if (tries++ < 20) setTimeout(look, 500); else window.mimiReady = 'user';
    })();
})(MIMI_DRAFT);
