(function () {
    "use strict";

    var content = document.getElementById("content");
    var breadcrumb = document.getElementById("breadcrumb");
    var searchInput = document.getElementById("search");
    var viewer = document.getElementById("viewer");
    var viewerTitle = document.getElementById("viewer-title");
    var viewerBody = document.getElementById("viewer-body");
    var viewerDownload = document.getElementById("viewer-download");
    var viewerClose = document.getElementById("viewer-close");

    var currentEntries = [];
    var currentPath = "";

    var ICONS = {
        folder: "\uD83D\uDCC1",
        video: "\uD83C\uDFAC",
        audio: "\uD83C\uDFB5",
        image: "\uD83D\uDDBC\uFE0F",
        pdf: "\uD83D\uDCC4",
        text: "\uD83D\uDCDD",
        file: "\uD83D\uDCC4"
    };

    function rawUrl(path, download) {
        var u = "/raw?path=" + encodeURIComponent(path);
        if (download) u += "&download=1";
        return u;
    }

    function formatSize(bytes) {
        if (!bytes) return "";
        var units = ["B", "KB", "MB", "GB", "TB"];
        var i = 0;
        var n = bytes;
        while (n >= 1024 && i < units.length - 1) { n /= 1024; i++; }
        return (i === 0 ? n : n.toFixed(1)) + " " + units[i];
    }

    function formatDate(ms) {
        if (!ms) return "";
        try { return new Date(ms).toLocaleDateString(); } catch (e) { return ""; }
    }

    function parentPath(path) {
        if (!path) return "";
        var idx = path.lastIndexOf("/");
        return idx >= 0 ? path.substring(0, idx) : "";
    }

    function load(path) {
        currentPath = path || "";
        searchInput.value = "";
        content.innerHTML = '<div class="loading">Loading...</div>';
        fetch("/api/list?path=" + encodeURIComponent(currentPath))
            .then(function (r) {
                if (!r.ok) throw new Error("HTTP " + r.status);
                return r.json();
            })
            .then(function (data) {
                currentEntries = data.entries || [];
                renderBreadcrumb(currentPath);
                render(currentEntries);
                history.replaceState(null, "", "#" + encodeURIComponent(currentPath));
            })
            .catch(function (err) {
                content.innerHTML = '<div class="error">Could not load this folder. ' + err.message + "</div>";
            });
    }

    function renderBreadcrumb(path) {
        breadcrumb.innerHTML = "";
        var home = document.createElement("a");
        home.textContent = "Home";
        home.onclick = function () { load(""); };
        breadcrumb.appendChild(home);

        if (!path) {
            home.className = "current";
            return;
        }

        var parts = path.split("/");
        var acc = "";
        parts.forEach(function (part, i) {
            var sep = document.createElement("span");
            sep.className = "sep";
            sep.textContent = "/";
            breadcrumb.appendChild(sep);

            acc = acc ? acc + "/" + part : part;
            var crumbPath = acc;
            var el = document.createElement("a");
            el.textContent = part;
            if (i === parts.length - 1) {
                el.className = "current";
            } else {
                el.onclick = function () { load(crumbPath); };
            }
            breadcrumb.appendChild(el);
        });
    }

    function render(entries) {
        if (!entries.length) {
            content.innerHTML = '<div class="empty">This folder is empty.</div>';
            return;
        }
        content.innerHTML = "";
        entries.forEach(function (entry) {
            content.appendChild(buildCard(entry));
        });
    }

    function buildCard(entry) {
        var kind = entry.isDir ? "folder" : (entry.kind || "file");
        var card = document.createElement("div");
        card.className = "card";

        var icon = document.createElement("div");
        icon.className = "icon " + kind;
        icon.textContent = ICONS[kind] || ICONS.file;
        card.appendChild(icon);

        var meta = document.createElement("div");
        meta.className = "meta";
        var name = document.createElement("div");
        name.className = "name";
        name.textContent = entry.name;
        var sub = document.createElement("div");
        sub.className = "sub";
        sub.textContent = entry.isDir
            ? "Folder"
            : (formatSize(entry.size) + (entry.modified ? "  -  " + formatDate(entry.modified) : ""));
        meta.appendChild(name);
        meta.appendChild(sub);
        card.appendChild(meta);

        if (!entry.isDir) {
            var actions = document.createElement("div");
            actions.className = "row-actions";

            var openBtn = document.createElement("a");
            openBtn.className = "mini-btn";
            openBtn.textContent = "Open";
            openBtn.href = rawUrl(entry.path, false);
            openBtn.target = "_blank";
            openBtn.onclick = function (e) { e.stopPropagation(); };
            actions.appendChild(openBtn);

            var dl = document.createElement("a");
            dl.className = "mini-btn";
            dl.textContent = "Download";
            dl.href = rawUrl(entry.path, true);
            dl.setAttribute("download", entry.name);
            dl.onclick = function (e) { e.stopPropagation(); };
            actions.appendChild(dl);

            card.appendChild(actions);
        }

        card.onclick = function () {
            if (entry.isDir) {
                load(entry.path);
            } else {
                openViewer(entry);
            }
        };
        return card;
    }

    function openViewer(entry) {
        viewerTitle.textContent = entry.name;
        viewerDownload.href = rawUrl(entry.path, true);
        viewerDownload.setAttribute("download", entry.name);
        viewerBody.innerHTML = "";

        var kind = entry.kind || "file";
        var src = rawUrl(entry.path, false);

        if (kind === "video") {
            var video = document.createElement("video");
            video.src = src;
            video.controls = true;
            video.autoplay = true;
            video.setAttribute("playsinline", "");
            viewerBody.appendChild(video);
        } else if (kind === "audio") {
            var audio = document.createElement("audio");
            audio.src = src;
            audio.controls = true;
            audio.autoplay = true;
            viewerBody.appendChild(audio);
        } else if (kind === "image") {
            var img = document.createElement("img");
            img.src = src;
            img.alt = entry.name;
            viewerBody.appendChild(img);
        } else if (kind === "pdf") {
            var frame = document.createElement("iframe");
            frame.src = src;
            viewerBody.appendChild(frame);
        } else if (kind === "text") {
            var pre = document.createElement("pre");
            pre.className = "text-view";
            pre.textContent = "Loading...";
            fetch(src).then(function (r) { return r.text(); }).then(function (t) {
                pre.textContent = t;
            }).catch(function () { pre.textContent = "Could not load file."; });
            viewerBody.appendChild(pre);
        } else {
            // Unknown type: just offer download.
            window.open(rawUrl(entry.path, true), "_blank");
            return;
        }

        viewer.classList.remove("hidden");
    }

    function closeViewer() {
        viewer.classList.add("hidden");
        viewerBody.innerHTML = "";
    }

    viewerClose.onclick = closeViewer;
    viewer.querySelector(".viewer-backdrop").onclick = closeViewer;
    document.addEventListener("keydown", function (e) {
        if (e.key === "Escape" && !viewer.classList.contains("hidden")) closeViewer();
    });

    searchInput.addEventListener("input", function () {
        var q = searchInput.value.trim().toLowerCase();
        if (!q) { render(currentEntries); return; }
        var filtered = currentEntries.filter(function (e) {
            return e.name.toLowerCase().indexOf(q) !== -1;
        });
        render(filtered);
    });

    var initial = "";
    if (location.hash && location.hash.length > 1) {
        try { initial = decodeURIComponent(location.hash.substring(1)); } catch (e) {}
    }
    load(initial);
})();
