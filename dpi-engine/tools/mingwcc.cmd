@echo off
rem Link Rust's windows-gnu target with MinGW-w64. Put mingw64\bin on PATH.
x86_64-w64-mingw32-gcc.exe %*
