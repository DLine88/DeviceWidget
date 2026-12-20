package com.zhaojq.widget;

import com.sun.jna.*;
import com.sun.jna.platform.win32.Guid;
import com.sun.jna.ptr.IntByReference;
import com.sun.jna.ptr.PointerByReference;
import com.sun.jna.win32.StdCallLibrary;

/** cfgmgr32.dll 的最小映射。Windows 的 DEVINST 是 32 位整数，通知句柄才是指针。 */
interface ConfigManager extends StdCallLibrary {
    ConfigManager API = Native.load("cfgmgr32", ConfigManager.class);
    int CM_Locate_DevNodeW(IntByReference root, Pointer id, int flags);
    int CM_Get_Child(IntByReference child, int parent, int flags);
    int CM_Get_Sibling(IntByReference sibling, int node, int flags);
    int CM_Get_Device_IDW(int node, char[] id, int characters, int flags);
    int CM_Get_DevNode_PropertyW(int node, Pointer key, IntByReference type,
                                Pointer buffer, IntByReference bytes, int flags);
    int CM_Register_Notification(Pointer filter, Pointer context, Listener callback, PointerByReference handle);
    int CM_Unregister_Notification(Pointer handle);

    interface Listener extends StdCallCallback {
        int onEvent(Pointer handle, Pointer context, int action, Pointer data, int size);
    }

    /** DEVPROPKEY 在内存中按 16 字节 GUID + 4 字节属性编号排列。GUID 由 JNA 处理字节序。 */
    static Memory key(String guid, int property) {
        Guid.GUID value = new Guid.GUID(guid);
        value.write();
        Memory key = new Memory(20);
        key.write(0, value.getPointer().getByteArray(0, 16), 0, 16);
        key.setInt(16, property);
        return key;
    }
}
