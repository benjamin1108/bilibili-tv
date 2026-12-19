package tv.bilibili.lite.ui.page;

/**
 * 顶层主壳宿主回调接口。
 */
public interface ShellHost {
    void focusTopNav();
    void openPhoneHelper(boolean search);
    void checkForUpdates();
    void openLogin(boolean addAccount);
    void openAccountSwitcher();
    void applyThemeInPlace();
    void notice(String message);
}
