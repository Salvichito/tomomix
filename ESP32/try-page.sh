#!/bin/bash
# Opens the install page from this computer, to try it before it is on the website. Ctrl-C closes it.
here=$(cd "$(dirname "$0")" && pwd)
folder=$(mktemp -d)
trap 'rm -rf "$folder"' EXIT
ln -s "$here"/web/* "$here/firmware" "$folder/"
port=${PAGE_PORT:-8154}
address="http://localhost:$port/?$(date +%s)" # a new address each time, and nothing kept: always the latest page
echo "The install page is at $address (Chrome or Edge). Press Ctrl-C here when you're done."
(sleep 1; open -a "Google Chrome" "$address" 2>/dev/null || true) &
python3 - "$port" "$folder" 2>/dev/null <<'END'
import functools, http.server, sys

class Page(http.server.SimpleHTTPRequestHandler):
    def end_headers(self):
        self.send_header("Cache-Control", "no-store")
        super().end_headers()

server = http.server.ThreadingHTTPServer(("127.0.0.1", int(sys.argv[1])), functools.partial(Page, directory=sys.argv[2]))
try:
    server.serve_forever()
except KeyboardInterrupt:
    pass
END
[ $? = 0 ] || echo "The page couldn't start. If it is still open in another Terminal window, press Ctrl-C there first."
