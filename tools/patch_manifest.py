"""Rewrite the official 3.1.0.1132 AndroidManifest.xml for the UMod shell.

usage: patch_manifest.py IN_AndroidManifest.xml OUT_AndroidManifest.xml THEME_RES_ID

Works by allowlist: the application keeps no activity, service, receiver or provider of the original; the only
component is umod.app.UmodActivity. INTERNET is the only permission: the song importer searches two MIDI sites. Everything
else in the process is kept offline, see umod.song.MidiSites.guard and goOffline in native/umod.cpp.
"""
import os, sys
sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
import axml
from axml import STRING, REFERENCE, INT_DEC, INT_HEX, BOOL, Element

TRUE, FALSE = 0xFFFFFFFF, 0
# Another id than the original game, so both can be installed. Same length: the engine has paths with it built in.
ORIGINAL, PACKAGE = "com.cmplay.tiles2", "com.umod.tilesapp"
assert len(ORIGINAL) == len(PACKAGE)
A = dict(theme=0x01010000, label=0x01010001, name=0x01010003, exported=0x01010010, launchMode=0x0101001D,
         screenOrientation=0x0101001E, configChanges=0x0101001F, value=0x01010024, minSdkVersion=0x0101020C,
         versionCode=0x0101021B, windowSoftInputMode=0x0101022B, resizeableActivity=0x010104F6,
         usesCleartextTraffic=0x010104EC, appCategory=0x01010545,
         mimeType=0x01010026, scheme=0x01010027, host=0x01010028, pathPattern=0x0101002C)


def patch(data, theme):
    doc = axml.parse(data)
    m = doc.root
    assert m.get("package") == ORIGINAL and m.get("versionCode") == 50101132, "not the official 3.1.0.1132 manifest"
    app, = m.find("application")
    sdk, = m.find("uses-sdk")
    assert app.get("name") == "com.cmplay.tile2.GameApp" and sdk.get("targetSdkVersion") == 28
    launchers = [a for a in app.find("activity") if any(
        c.get("name") == "android.intent.category.LAUNCHER" for f in a.find("intent-filter") for c in f.children)]
    assert [a.get("name") for a in launchers] == ["com.cmplay.tile2.ui.AppActivity"], "unexpected launcher activity"

    removed = {}
    for e in m.children + app.children:
        if e.name not in ("application", "uses-sdk", "supports-screens"):
            removed[e.name] = removed.get(e.name, 0) + 1
    m.set("versionCode", A["versionCode"], INT_DEC, m.get("versionCode") + 1)
    sdk.set("minSdkVersion", A["minSdkVersion"], INT_DEC, 21)  # arm64 only
    m.children = [e for e in m.children if e.name in ("application", "uses-sdk", "supports-screens")]

    net = Element(None, "uses-permission")
    net.set("name", A["name"], STRING, "android.permission.INTERNET")
    m.children.insert(0, net)
    m.set("package", 0, STRING, PACKAGE, ns=None)
    app.set("name", A["name"], STRING, "umod.app.UmodApp")
    app.set("label", A["label"], STRING, "UMod")
    app.set("theme", A["theme"], REFERENCE, theme)
    app.set("appCategory", A["appCategory"], INT_DEC, 0)  # game
    app.set("usesCleartextTraffic", A["usesCleartextTraffic"], BOOL, FALSE)
    app.unset("networkSecurityConfig")

    lib = Element(None, "meta-data")  # read by GameApp.doLoadNativeLibraries
    lib.set("name", A["name"], STRING, "android.app.lib_name")
    lib.set("value", A["value"], STRING, "cocos2dcpp")

    act = Element(None, "activity")
    act.set("name", A["name"], STRING, "umod.app.UmodActivity")
    act.set("label", A["label"], STRING, "UMod")
    act.set("theme", A["theme"], REFERENCE, theme)
    act.set("exported", A["exported"], BOOL, TRUE)
    act.set("launchMode", A["launchMode"], INT_DEC, 2)  # singleTask: the engine supports one instance per process
    act.set("screenOrientation", A["screenOrientation"], INT_DEC, 1)  # portrait
    act.set("windowSoftInputMode", A["windowSoftInputMode"], INT_HEX, 0x10)  # adjustResize
    act.set("configChanges", A["configChanges"], INT_HEX, 0x5000FFFF)  # the engine cannot be recreated: handle them all
    act.set("resizeableActivity", A["resizeableActivity"], BOOL, FALSE)
    flt = Element(None, "intent-filter")
    for tag, v in (("action", "android.intent.action.MAIN"), ("category", "android.intent.category.LAUNCHER")):
        e = Element(None, tag)
        e.set("name", A["name"], STRING, v)
        flt.children.append(e)
    act.children = [flt]
    # "Open with" for MIDI files, and sharing of anything the importer can read
    midi = ("audio/midi", "audio/x-midi", "audio/mid", "audio/sp-midi", "application/x-midi")
    # A pattern's .* ends at the first match of what follows it: names with more dots need patterns of their own
    names = [r".*\." + r".*\." * dots + end for dots in range(4) for end in ("mid", "midi", "MID", "MIDI")]
    for action, types, paths in (("VIEW", midi, ()), ("VIEW", ("application/octet-stream",), names),
                                 ("SEND", ("audio/*", "application/x-midi", "application/octet-stream"), ())):
        f = Element(None, "intent-filter")
        entries = [("action", {"name": "android.intent.action." + action}), ("category", {"name": "android.intent.category.DEFAULT"})]
        entries += [("data", {"mimeType": t}) for t in types] + [("data", {"pathPattern": p}) for p in paths]
        if action == "VIEW":
            entries.append(("data", {"scheme": "content", "host": "*"}))
        for tag, attrs in entries:
            e = Element(None, tag)
            for k, v in attrs.items():
                e.set(k, A[k], STRING, v)
            f.children.append(e)
        act.children.append(f)
    app.children = [lib, act]
    return doc.encode(), removed


if __name__ == "__main__":
    out, removed = patch(open(sys.argv[1], "rb").read(), int(sys.argv[3], 0))
    open(sys.argv[2], "wb").write(out)
    print("manifest: removed " + ", ".join(f"{n} {k}" for k, n in sorted(removed.items())))
