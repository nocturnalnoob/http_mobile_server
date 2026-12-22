(function () {
    "use strict";

    var $ = document.getElementById.bind(document);
    var content = $("content"), breadcrumb = $("breadcrumb"), search = $("search");
    var viewer = $("viewer"), viewerBody = $("viewer-body");
    var entries = [], opener = null, request = 0;

    // Material Symbols
    var ICONS = {
        folder: "M4 20q-.8 0-1.4-.6T2 18V6q0-.8.6-1.4T4 4h6l2 2h8q.8 0 1.4.6T22 8v10q0 .8-.6 1.4T20 20z",
        video: "M8 19V5l11 7z",
        audio: "M10 21q-1.7 0-2.8-1.2T6 17t1.2-2.8T10 13q.6 0 1.1.1t.9.4V3h6v4h-4v10q0 1.7-1.2 2.8T10 21",
        image: "M5 21q-.8 0-1.4-.6T3 19V5q0-.8.6-1.4T5 3h14q.8 0 1.4.6T21 5v14q0 .8-.6 1.4T19 21zm1-4h12l-3.8-5-3 4L9 13z",
        file: "M6 22q-.8 0-1.4-.6T4 20V4q0-.8.6-1.4T6 2h8l6 6v12q0 .8-.6 1.4T18 22zm7-13h5l-5-5z"
    };

    function icon(kind) {
        var ns = "http://www.w3.org/2000/svg";
        var svg = document.createElementNS(ns, "svg"), path = document.createElementNS(ns, "path");
        svg.setAttribute("viewBox", "0 0 24 24");
        svg.setAttribute("aria-hidden", "true");
        path.setAttribute("d", ICONS[kind] || ICONS.file);
        svg.appendChild(path);
        return svg;
    }

    /** make("p", "class", child or text, ...) */
    function make(tag, className) {
        var el = document.createElement(tag);
        if (className) el.className = className;
        for (var i = 2; i < arguments.length; i++) el.append(arguments[i]);
        return el;
    }

    /** Lets long file names break after a dot instead of inside a word. */
    function breakable(name) { return name.replace(/[._-]+(?=\w)/g, "$&\u200b"); }

    function rawUrl(path, download) {
        return "/raw?path=" + encodeURIComponent(path) + (download ? "&download=1" : "");
    }

    function size(bytes) {
        var units = ["B", "KB", "MB", "GB", "TB"], i = 0;
        while (bytes >= 1000 && i < units.length - 1) { bytes /= 1000; i++; }
        return (i < 3 ? Math.round(bytes) : bytes.toFixed(1)) + " " + units[i];
    }

    function load(path) {
        var mine = ++request;
        search.value = "";
        renderPath(path);
        fetch("/api/list?path=" + encodeURIComponent(path)).then(function (r) {
            if (!r.ok) throw new Error(r.status === 404 ? "This folder no longer exists." : "The phone answered with error " + r.status + ".");
            return r.json();
        }).then(function (data) {
            if (mine !== request) return;
            entries = data.entries || [];
            render(entries, "This folder is empty.");
        }).catch(function (e) {
            if (mine !== request) return;
            var again = make("button", "btn", "Try again");
            again.onclick = function () { load(path); };
            var text = e instanceof TypeError ? "The phone doesn't answer. Check that it is still sharing." : e.message;
            content.replaceChildren(make("div", "message", text, make("br"), again));
        });
    }

    /** The folder is part of the address, so the browser's back button works. */
    function go(path) { location.hash = encodeURIComponent(path); }

    function current() {
        try { return decodeURIComponent(location.hash.slice(1)); } catch (e) { return ""; }
    }

    function renderPath(path) {
        var parts = path ? path.split("/") : [];
        breadcrumb.replaceChildren();
        ["Films and files"].concat(parts).forEach(function (part, i) {
            var last = i === parts.length;
            var a = make("a", last ? "current" : "", part);
            if (last) a.setAttribute("aria-current", "page");
            else a.href = "#" + encodeURIComponent(parts.slice(0, i).join("/"));
            breadcrumb.append(a);
        });
        document.title = (parts[parts.length - 1] || "Films and files") + " - HTTP File Server";
    }

    function render(list, empty) {
        content.replaceChildren();
        if (!list.length) { content.append(make("p", "message", empty)); return; }
        section("Videos", "films", list.filter(function (e) { return e.kind === "video"; }), film);
        section("Folders", "folders", list.filter(function (e) { return e.isDir; }), folder);
        section("Other files", "files", list.filter(function (e) { return !e.isDir && e.kind !== "video"; }), file);
    }

    function section(title, className, list, build) {
        if (!list.length) return;
        var box = make("div", className);
        list.forEach(function (e) { box.append(build(e)); });
        content.append(make("h2", "", title), box);
    }

    function film(entry) {
        var frame = make("span", "frame", icon("video")), img = new Image();
        img.loading = "lazy";
        img.alt = "";
        img.onload = function () { frame.replaceChildren(img); };
        img.onerror = function () { img.remove(); };
        img.src = "/thumb?w=480&path=" + encodeURIComponent(entry.path);
        frame.append(img);
        var b = make("button", "film", frame, make("span", "name", breakable(entry.name)), make("span", "info", size(entry.size)));
        b.onclick = function () { open(entry, b); };
        return b;
    }

    function folder(entry) {
        var b = make("button", "folder", icon("folder"), breakable(entry.name));
        b.onclick = function () { go(entry.path); };
        return b;
    }

    function file(entry) {
        var text = make("span", "", make("span", "name", breakable(entry.name)), make("span", "info", size(entry.size)));
        var b = make("button", "", icon(entry.kind), text);
        b.onclick = function () { open(entry, b); };
        var save = make("a", "btn", "Download");
        save.href = rawUrl(entry.path, true);
        save.download = entry.name;
        return make("div", "file", b, save);
    }

    function open(entry, from) {
        var src = rawUrl(entry.path, false), body;
        if (entry.kind === "video" || entry.kind === "audio") {
            body = make(entry.kind);
            body.controls = body.autoplay = true;
            body.playsInline = true;
            body.onerror = function () { note("This browser can't play this file. Download it and open it in a video player."); };
        } else if (entry.kind === "image") {
            body = make("img");
            body.alt = entry.name;
        } else if (entry.kind === "pdf") {
            body = make("iframe");
            body.title = entry.name;
        } else if (entry.kind === "text") {
            body = make("pre");
            fetch(src).then(function (r) { return r.text(); }).then(function (t) { body.textContent = t; })
                .catch(function () { note("The file could not be loaded."); });
        } else {
            location.href = rawUrl(entry.path, true);
            return;
        }
        if (entry.kind !== "text") body.src = src;
        opener = from;
        $("viewer-title").textContent = entry.name;
        $("viewer-download").href = rawUrl(entry.path, true);
        $("viewer-download").download = entry.name;
        viewerBody.replaceChildren(body);
        viewer.classList.remove("hidden");
        document.body.style.overflow = "hidden";
        $("viewer-close").focus();
    }

    function note(text) {
        var old = viewer.querySelector(".viewer-note");
        if (old) old.remove();
        viewer.append(make("p", "viewer-note", text));
    }

    function close() {
        if (viewer.classList.contains("hidden")) return;
        var media = viewerBody.querySelector("video, audio");
        if (media) { media.onerror = null; media.pause(); media.removeAttribute("src"); media.load(); }   // ends the download
        viewerBody.replaceChildren();
        var old = viewer.querySelector(".viewer-note");
        if (old) old.remove();
        viewer.classList.add("hidden");
        document.body.style.overflow = "";
        if (opener) opener.focus();
    }

    $("viewer-close").onclick = close;
    document.addEventListener("keydown", function (e) { if (e.key === "Escape") close(); });
    search.addEventListener("input", function () {
        var q = search.value.trim().toLowerCase();
        render(entries.filter(function (e) { return e.name.toLowerCase().indexOf(q) >= 0; }), q ? "Nothing here matches \"" + search.value.trim() + "\"." : "This folder is empty.");
    });
    window.addEventListener("hashchange", function () { close(); load(current()); });
    load(current());
})();
