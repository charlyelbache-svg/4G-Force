package com.zeusvision.auto4g;

interface INetworkShell {
    String execute(String command);
    void destroy() = 16777114;
}
