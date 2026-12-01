
package com.zeusvision.auto4g;

interface INetworkShell {
    String execute(String command) = 1;
    void destroy() = 16777114;
}
