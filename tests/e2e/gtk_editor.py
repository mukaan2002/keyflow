# GTK text editor used as the "other app" in the E2E test. Dumps its contents to a file.
import sys, gi
gi.require_version("Gtk", "3.0")
from gi.repository import Gtk, GLib
OUT = sys.argv[1]
w = Gtk.Window(title="Test Editor"); w.set_default_size(700, 300); w.move(40, 40)
tv = Gtk.TextView(); tv.set_wrap_mode(Gtk.WrapMode.WORD); w.add(tv)
buf = tv.get_buffer(); buf.set_text(sys.argv[2] if len(sys.argv) > 2 else "i has a apple and teh weather is nice today")
def select_all():
    buf.select_range(buf.get_start_iter(), buf.get_end_iter()); return False
def dump():
    open(OUT, "w").write(buf.get_text(buf.get_start_iter(), buf.get_end_iter(), True)); return True
GLib.timeout_add(300, select_all); GLib.timeout_add(200, dump)
w.connect("destroy", Gtk.main_quit); w.show_all(); Gtk.main()
