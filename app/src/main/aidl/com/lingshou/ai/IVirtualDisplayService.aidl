package com.lingshou.ai;

import android.view.Surface;

/**
 * 以 shell 身份（Shizuku 用户服务）运行的最小接口：只创建/释放本应用的虚拟显示器、
 * 在其上启动应用和按返回键。不提供任意命令执行。
 */
interface IVirtualDisplayService {
    /** Shizuku 约定的销毁事务码。 */
    void destroy() = 16777114;
    /** 创建可信虚拟显示器，返回 displayId；失败返回 -1，原因见 lastError()。 */
    int create(in Surface surface, int width, int height, int dpi) = 1;
    void release() = 2;
    /** 在本服务创建的显示器上启动 component（包名/类名）。返回 0 表示成功。 */
    int launch(String component) = 3;
    /** 在本服务创建的显示器上按返回键。 */
    boolean back() = 4;
    String lastError() = 5;
}
