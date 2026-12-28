Compile-time signatures of the few game classes the shell touches (official 3.1.0.1132; the obfuscated names are the
real ones). They are only on the javac/d8 classpath and never packaged. check_refs() in tools/patch_dex.py fails the
build when anything the shell references does not exist in the original dex files.
