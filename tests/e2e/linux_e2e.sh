#!/bin/bash
# Requires: Xvfb, openbox, xdotool, xclip, imagemagick, python3-gi (GTK 3), dbus-x11.
# Build first: npx tauri build --debug --no-bundle
# End-to-end: real Keyflow binary + real X11 global shortcut + clipboard capture/paste.
set -u
D=/tmp/keyflow-e2e; rm -rf $D; mkdir -p $D/config/app.keyflow.desktop
export DISPLAY=:99 XDG_CONFIG_HOME=$D/config ANTHROPIC_API_KEY=test-key-1234 KEYFLOW_ANTHROPIC_URL=http://127.0.0.1:8787/v1/messages RUST_LOG=warn
pkill -f "Xvfb :99" ; pkill -f mock_anthropic; pkill -f target/debug/keyflow; pkill -f editor.py; sleep 0.5
Xvfb :99 -screen 0 1280x800x24 >/dev/null 2>&1 & sleep 1
eval $(dbus-launch --sh-syntax)
openbox >/dev/null 2>&1 & sleep 0.5
python3 $(dirname $0)/mock_anthropic.py 8787 $D/requests.jsonl & sleep 0.3
echo '{"onboarded":true,"theme":"light"}' > $D/config/app.keyflow.desktop/settings.json
$(dirname $0)/../../src-tauri/target/debug/keyflow > $D/keyflow.log 2>&1 & sleep 3
python3 $(dirname $0)/gtk_editor.py $D/editor.txt & sleep 1.5
echo -n "USER CLIPBOARD BEFORE" | xclip -selection clipboard
xdotool search --name "Test Editor" windowactivate --sync; sleep 0.5
echo "active: $(xdotool getactivewindow getwindowname)"
xdotool key ctrl+shift+space; sleep 2.5
import -window root $D/1-toolbar.png
echo "active after shortcut: $(xdotool getactivewindow getwindowname)"
xdotool key Return; sleep 1.5
import -window root $D/2-after.png
echo "editor text: $(cat $D/editor.txt)"
echo "clipboard now: $(xclip -o -selection clipboard)"
# Second round: excluded/notice path - nothing selected.
xdotool search --name "Test Editor" windowactivate --sync; xdotool key ctrl+End; sleep 0.3
xdotool key ctrl+shift+space; sleep 1.2
import -window root $D/3-notice.png
sleep 2.5
echo "--- keyflow log"; cat $D/keyflow.log | tail -20
echo "--- request"; head -c 1500 $D/requests.jsonl

pkill -f "Xvfb :99"; pkill -f mock_anthropic.py; pkill -f gtk_editor.py
if [ "$(cat $D/editor.txt)" = "I have an apple and the weather is nice today." ]; then echo "PASS: selection replaced in place"; else echo "FAIL: editor text"; exit 1; fi
