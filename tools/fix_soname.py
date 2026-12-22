p=r"D:\deepseekharrnes\work\mm\zygisk\jni\Android.mk"
t=open(p,encoding="utf-8").read()
t=t.replace("-Wl,--exclude-libs,ALL -Wl,-soname,","-Wl,--exclude-libs,ALL -Wl,-soname,libnormsg_hide.so")
open(p,"w",encoding="utf-8",newline="\n").write(t)
print("soname fixed")
