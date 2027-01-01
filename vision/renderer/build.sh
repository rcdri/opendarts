#!/bin/sh
# Builds the renderer next to its source.
cd "$(dirname "$0")" && ${CXX:-g++} -O3 -march=native -ffast-math -fopenmp -shared -fPIC -o new.so dartsim.cpp && mv new.so libdartsim.so
