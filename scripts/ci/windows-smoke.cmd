@echo off
setlocal

call bin\jl.cmd -v || exit /b 1
call bin\jl.cmd doctor || exit /b 1
call bin\jlr.cmd examples\hello\Hello.jl || exit /b 1
call bin\jlr.cmd --cp lib\demo-classlib.jar examples\classpath\UseLibrary.jl || exit /b 1
call bin\jlr.cmd --module-path mods --add-modules demo.lib examples\modules\UseModule.jl || exit /b 1

cd bin || exit /b 1
call jlr.cmd ..\examples\hello\Hello.jl || exit /b 1
call jlr.cmd --module-path ..\mods --add-modules demo.lib ..\examples\modules\UseModule.jl || exit /b 1
