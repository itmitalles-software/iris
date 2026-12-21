#!/usr/bin/env python3
"""Check the static website: local references, in-page anchors and duplicate ids.

Usage: check_website.py [website-dir]   (default: website)

For every *.html file in the directory this verifies that

- each relative `href`, `src` and `srcset` target exists on disk,
- each `#fragment` link points at an `id` (or `name`) in the same page,
- no `id` appears twice in a page.

External links (http, https, protocol-relative, mailto, tel, data, javascript)
are only counted: probing them in CI would make the check flaky. Findings are
printed as GitHub `::error::` annotations; the exit status is 1 when any exist.
Standard library only.
"""

import sys
from html.parser import HTMLParser
from pathlib import Path
from urllib.parse import unquote, urlsplit

EXTERNAL = ("http:", "https:", "//", "mailto:", "tel:", "data:", "javascript:")


class Page(HTMLParser):
    def __init__(self):
        super().__init__(convert_charrefs=True)
        self.ids = []
        self.anchors = []
        self.files = []
        self.external = 0

    def _ref(self, value):
        value = (value or "").strip()
        if not value:
            return
        if value.startswith("#"):
            if value != "#":
                self.anchors.append(unquote(value[1:]))
        elif value.lower().startswith(EXTERNAL):
            self.external += 1
        else:
            self.files.append(urlsplit(value).path)

    def handle_starttag(self, tag, attrs):
        for name, value in attrs:
            if name in ("id", "name") and value:
                self.ids.append(value)
            elif name in ("href", "src"):
                self._ref(value)
            elif name == "srcset" and value:
                for candidate in value.split(","):
                    parts = candidate.split()
                    if parts:
                        self._ref(parts[0])


def check(directory):
    errors = 0
    external = 0
    pages = sorted(directory.glob("*.html"))
    if not pages:
        print(f"::error::no HTML page found in {directory}")
        return 1
    for page_path in pages:
        page = Page()
        page.feed(page_path.read_text(encoding="utf-8"))
        external += page.external
        seen = set()
        for ident in page.ids:
            if ident in seen:
                print(f"::error file={page_path}::duplicate id \"{ident}\"")
                errors += 1
            seen.add(ident)
        for anchor in sorted(set(page.anchors)):
            if anchor not in seen:
                print(f"::error file={page_path}::link to #{anchor} has no matching id")
                errors += 1
        for ref in sorted(set(page.files)):
            if not ref:
                continue
            target = (page_path.parent / unquote(ref)).resolve()
            inside = directory.resolve() in target.parents
            if not inside or not target.exists():
                print(f"::error file={page_path}::missing or outside the site: {ref}")
                errors += 1
        print(f"{page_path.name}: {len(set(page.anchors))} anchors, {len(set(page.files))} local files, {page.external} external links")
    print(f"external links are not probed ({external} found)")
    return 1 if errors else 0


if __name__ == "__main__":
    site = Path(sys.argv[1] if len(sys.argv) > 1 else "website")
    sys.exit(check(site))
