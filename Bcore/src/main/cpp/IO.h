



#ifndef VIRTUALM_IO_H
#define VIRTUALM_IO_H

#include <jni.h>

#include <list>
#include <iostream>
#include <string>
#include "BoxCore.h"

using namespace std;

class IO {
public:
    static void init(JNIEnv *env);

    struct RelocateInfo {
        std::string targetPath;
        std::string relocatePath;
    };

    static void addRule(const char *targetPath, const char *relocatePath);

    // mvp50: serialize rules for child processes (LD_PRELOAD hook
    // inheritance): "target\trelocate\n" lines.
    static std::string serializeRules();
    static void addRulesFromString(const char *serialized);

    static jstring redirectPath(JNIEnv *env, jstring path);

    static jobject redirectPath(JNIEnv *env, jobject path);

    static const char *redirectPath(const char *__path);

    // Rewrite every embedded occurrence of a rule target path inside a
    // string (env values like PATH=/data/data/<guest>/files/usr/bin:...,
    // argv entries). Returns true if anything changed. Used by the
    // execve hook so child processes inherit virtual, not guest-literal,
    // paths (mvp32 Termux bootstrap).
    static bool rewriteEmbeddedPaths(std::string *value);

    // True only for system-owned resource-overlay paths that must stay
    // invisible to guests (see IO.cpp). Guest-owned files are never matched.
    static bool isBlockedSystemPath(const char *__path);
};


#endif 
