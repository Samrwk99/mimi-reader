// Fills in a site's own reply form with what was written in the app, and notes when the site says
// the post went through. The user passes the site's check and sends the form.
(function (draft) {
    if (window.mimiForm) return;
    window.mimiForm = true;

    var TEXT = ['body', 'message', 'comment', 'com'];

    function remember(key, value) {
        try {
            if (value) sessionStorage.setItem(key, value); else sessionStorage.removeItem(key);
        } catch (e) { /* Storage can be switched off. */ }
    }

    function recall(key) {
        try { return sessionStorage.getItem(key); } catch (e) { return null; }
    }

    function posted(thread, post) {
        remember('mimiSent', null);
        window.mimiPosted = String(thread || 0) + '/' + String(post);
        remember('mimiPosted', window.mimiPosted);
    }

    // ---- what the site answers

    function numbersIn(address) {
        var found = /\/(?:res|threads?)\/(\d+)[^#]*(?:#[a-z]*(\d+))?/i.exec(address || '');
        return found ? { thread: found[1], post: found[2] } : null;
    }

    function readAnswer(answer) {
        var data = answer;
        if (typeof answer === 'string') {
            try { data = JSON.parse(answer); } catch (e) { data = null; }
        }
        remember('mimiSent', null);
        if (!data || typeof data !== 'object' || data.error || data.errors) return;
        var link = numbersIn(data.redirect) || {};
        // In turn: vichan, jschan, lynxchan and 2ch.
        var post = data.id || data.postId || (data.status === 'ok' && data.data) || (data.result === 1 && (data.num || data.thread));
        if (/^\d+$/.test(String(post)) && Number(post) > 0) {
            posted(draft.thread || link.thread || post, post);
        }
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
                this.addEventListener('load', function () {
                    var text = this.responseType === '' || this.responseType === 'text';
                    readAnswer(text ? this.responseText : this.response);
                });
            }
            return open.apply(this, arguments);
        };
        if (fetchPage) {
            window.fetch = function (target, options) {
                var result = fetchPage.apply(this, arguments);
                if (isPosting(options && options.method || target && target.method, target && target.url || target)) {
                    result.then(function (answer) { return answer.clone().text(); }).then(readAnswer, function () {});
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
    function show(form) {
        for (var part = form; part && part !== document.body; part = part.parentElement) {
            if (getComputedStyle(part).display === 'none') part.style.setProperty('display', 'block', 'important');
        }
        form.scrollIntoView();
    }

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
        } else if (drop) {
            drop.dispatchEvent(new DragEvent('drop', { bubbles: true, cancelable: true, dataTransfer: list(files) }));
        }
    }

    function start(text) {
        var form = text.form;
        listen();
        show(form);
        setValue(text, draft.comment);
        fill(form, ['name'], draft.name);
        fill(form, ['email'], draft.email);
        fill(form, ['subject', 'sub'], draft.subject);
        fill(form, ['password', 'postpassword', 'pwd'], draft.password);
        if (draft.spoiler) {
            form.querySelectorAll('input[name=spoiler], input[name=spoiler_all]').forEach(function (box) {
                box.checked = true;
                changed(box);
            });
        }
        // A page that sends the form the plain way shows the result as a page of its own.
        form.addEventListener('submit', function () { remember('mimiSent', '1'); }, true);
        if (draft.files.length) {
            Promise.all(draft.files.map(function (file) {
                return fetchPage.call(window, file.address).then(function (answer) { return answer.blob(); })
                        .then(function (data) { return new File([data], file.name, { type: file.type }); });
            })).then(function (files) { attach(form, files); }, function () {});
        }
        window.mimiFilled = true;
    }

    var before = recall('mimiPosted');
    if (before) {
        window.mimiPosted = before;
        return;
    }
    if (recall('mimiSent')) {
        remember('mimiSent', null);
        var result = numbersIn(location.href);
        if (result && result.post) posted(result.thread, result.post);
        // Filling it in again could send the same post twice.
        return;
    }
    var tries = 0;
    (function look() {
        var text = findText();
        if (text) start(text); else if (tries++ < 20) setTimeout(look, 500);
    })();
})(MIMI_DRAFT);
