package com.keymapper.diag;
interface IEngine {
    void setProfile(String profile, int width, int height) = 1;
    String status() = 2;
    void destroy() = 16777114;
}
