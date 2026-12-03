package app.andronix.ubuntuterm;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
import android.content.Intent;
import android.net.Uri;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.provider.Settings;
import android.text.InputType;
import android.util.Log;
import android.view.KeyEvent;
import android.view.MotionEvent;
import android.view.View;
import android.view.WindowManager;
import android.view.inputmethod.InputMethodManager;
import android.widget.Button;
import android.widget.ProgressBar;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

import com.termux.terminal.TerminalSession;
import com.termux.terminal.TerminalSessionClient;
import com.termux.view.TerminalView;
import com.termux.view.TerminalViewClient;

import java.io.File;
import java.nio.charset.StandardCharsets;

/**
 * Ubuntu Terminal — a standalone Ubuntu environment for Android, no root,
 * no Termux. Built on the Andronix 2.0 approach: PRoot + the distro's own
 * root filesystem (see the Andronix repository this app ships with).
 *
 * Flow: first launch downloads and extracts an official Ubuntu base rootfs
 * (arm64), then every launch starts PRoot and drops you into a bash shell.
 */
public class MainActivity extends Activity implements TerminalSessionClient, TerminalViewClient {

    private static final String TAG = "UbuntuTerminal";

    private TerminalView mTerminalView;
    private TerminalSession mSession;
    private ScrollView mSetupView;
    private TextView mStatusText;
    private TextView mDetailText;
    private ProgressBar mProgressBar;
    private Button mRetryButton;
    private Button mStorageButton;
    private ExtraKeysBar mExtraKeys;
    private final Handler mMain = new Handler(Looper.getMainLooper());
    private boolean mCtrlSticky;
    private boolean mExitDialogShown;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        setContentView(R.layout.activity_main);

        mTerminalView = findViewById(R.id.terminal_view);
        mSetupView = findViewById(R.id.setup_scroll);
        mStatusText = findViewById(R.id.setup_status);
        mDetailText = findViewById(R.id.setup_detail);
        mProgressBar = findViewById(R.id.setup_progress);
        mRetryButton = findViewById(R.id.setup_retry);
        mStorageButton = findViewById(R.id.setup_storage);
        mExtraKeys = findViewById(R.id.extra_keys);

        mTerminalView.setTerminalViewClient(this);
        mTerminalView.setTextSize(28);
        mTerminalView.setFocusableInTouchMode(true);

        mExtraKeys.setListener(new ExtraKeysBar.Listener() {
            @Override
            public void onKey(String bytes) {
                if (mSession != null) {
                    byte[] b = bytes.getBytes(StandardCharsets.UTF_8);
                    mSession.write(b, 0, b.length);
                }
            }

            @Override
            public void onCtrl() {
                mCtrlSticky = !mCtrlSticky;
            }
        });

        mRetryButton.setOnClickListener(v -> runSetup());
        mStorageButton.setOnClickListener(v -> openStorageSettings());

        if (UbuntuInstaller.isInstalled(this)) {
            startTerminal();
        } else {
            runSetup();
        }
    }

    // ---------------------------------------------------------------------
    // First-run setup: fetch the official Ubuntu base rootfs and unpack it.
    // ---------------------------------------------------------------------

    private void runSetup() {
        mSetupView.setVisibility(View.VISIBLE);
        mTerminalView.setVisibility(View.GONE);
        mExtraKeys.setVisibility(View.GONE);
        mRetryButton.setVisibility(View.GONE);
        mStorageButton.setVisibility(View.GONE);
        mProgressBar.setIndeterminate(true);
        mStatusText.setText(getString(R.string.setup_starting));
        mDetailText.setText("");

        final UbuntuInstaller installer = new UbuntuInstaller();
        new Thread(() -> installer.install(this, new UbuntuInstaller.Listener() {
            @Override
            public void onStatus(final String msg) {
                mMain.post(() -> mStatusText.setText(msg));
            }

            @Override
            public void onProgress(final long done, final long total) {
                mMain.post(() -> {
                    if (total > 0) {
                        mProgressBar.setIndeterminate(false);
                        mProgressBar.setMax(100);
                        mProgressBar.setProgress((int) (done * 100 / total));
                        mDetailText.setText((done / (1024 * 1024)) + " MB / " + (total / (1024 * 1024)) + " MB");
                    }
                });
            }

            @Override
            public void onError(final String msg) {
                mMain.post(() -> {
                    mProgressBar.setIndeterminate(false);
                    mProgressBar.setProgress(0);
                    mStatusText.setText(getString(R.string.setup_failed));
                    mDetailText.setText(msg);
                    mRetryButton.setVisibility(View.VISIBLE);
                });
            }

            @Override
            public void onDone() {
                mMain.post(() -> startTerminal());
            }
        }), "ubuntu-setup").start();
    }

    // ---------------------------------------------------------------------
    // Terminal session (PRoot + Ubuntu bash).
    // ---------------------------------------------------------------------

    private void startTerminal() {
        mSetupView.setVisibility(View.GONE);
        mTerminalView.setVisibility(View.VISIBLE);
        mExtraKeys.setVisibility(View.VISIBLE);

        String rootfs = new File(getFilesDir(), "ubuntu-rootfs").getAbsolutePath();
        String proot = getApplicationInfo().nativeLibraryDir + "/libproot.so";
        if (!new File(proot).exists()) {
            showFatal(getString(R.string.error_proot_missing));
            return;
        }

        ProotBuilder pb = new ProotBuilder(this);
        pb.prepareLibraries();
        String[] args = pb.args(rootfs);
        String[] env = pb.env();

        if (mSession != null) {
            mSession.finishIfRunning();
        }
        // cwd is the HOST working directory for the proot process itself;
        // the guest cwd comes from proot's `-w /root`.
        mSession = new TerminalSession(proot, getFilesDir().getAbsolutePath(), args, env, 2000, this);
        mTerminalView.attachSession(mSession);
        mTerminalView.requestFocus();
        showKeyboard();
    }

    private void showKeyboard() {
        InputMethodManager imm = (InputMethodManager) getSystemService(Context.INPUT_METHOD_SERVICE);
        if (imm != null) {
            imm.showSoftInput(mTerminalView, InputMethodManager.SHOW_IMPLICIT);
        }
    }

    private void showFatal(String msg) {
        new AlertDialog.Builder(this)
                .setTitle(R.string.error_title)
                .setMessage(msg)
                .setPositiveButton(android.R.string.ok, (d, w) -> finish())
                .show();
    }

    private void openStorageSettings() {
        try {
            startActivity(new Intent(Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION,
                    Uri.parse("package:" + getPackageName())));
        } catch (Exception e) {
            try {
                startActivity(new Intent(Settings.ACTION_MANAGE_ALL_FILES_ACCESS_PERMISSION));
            } catch (Exception ignored) {
                Toast.makeText(this, R.string.storage_open_failed, Toast.LENGTH_SHORT).show();
            }
        }
    }

    @Override
    public void onBackPressed() {
        if (mExitDialogShown) {
            finish();
            return;
        }
        mExitDialogShown = true;
        new AlertDialog.Builder(this)
                .setTitle(R.string.exit_title)
                .setMessage(R.string.exit_message)
                .setPositiveButton(R.string.exit_yes, (d, w) -> finish())
                .setNegativeButton(R.string.exit_no, (d, w) -> mExitDialogShown = false)
                .setOnCancelListener(d -> mExitDialogShown = false)
                .show();
    }

    // ---------------------------------------------------------------------
    // TerminalSessionClient
    // ---------------------------------------------------------------------

    @Override
    public void onTextChanged(TerminalSession changedSession) {
        mTerminalView.onScreenUpdated();
    }

    @Override
    public void onTitleChanged(TerminalSession changedSession) {
        setTitle(getString(R.string.app_name) + " — " + changedSession.getTitle());
    }

    @Override
    public void onSessionFinished(TerminalSession finishedSession) {
        final int code = finishedSession.getExitStatus();
        mMain.post(() -> {
            new AlertDialog.Builder(this)
                    .setTitle(R.string.session_ended_title)
                    .setMessage(getString(R.string.session_ended_message, code))
                    .setCancelable(false)
                    .setPositiveButton(R.string.restart, (d, w) -> startTerminal())
                    .setNegativeButton(R.string.close_app, (d, w) -> finish())
                    .show();
        });
    }

    @Override
    public void onCopyTextToClipboard(TerminalSession session, String text) {
        ClipboardManager cm = (ClipboardManager) getSystemService(Context.CLIPBOARD_SERVICE);
        if (cm != null) {
            cm.setPrimaryClip(new ClipData(null, new String[]{"text/plain"}, new ClipData.Item(text)));
        }
    }

    @Override
    public void onPasteTextFromClipboard(TerminalSession session) {
        ClipboardManager cm = (ClipboardManager) getSystemService(Context.CLIPBOARD_SERVICE);
        if (cm == null || cm.getPrimaryClip() == null || cm.getPrimaryClip().getItemCount() == 0) return;
        CharSequence paste = cm.getPrimaryClip().getItemAt(0).getText();
        if (paste != null && mSession != null) {
            byte[] b = paste.toString().getBytes(StandardCharsets.UTF_8);
            mSession.write(b, 0, b.length);
        }
    }

    @Override
    public void onBell(TerminalSession session) {
        Toast.makeText(this, R.string.bell, Toast.LENGTH_SHORT).show();
    }

    @Override
    public void onColorsChanged(TerminalSession session) {
        mTerminalView.onScreenUpdated();
    }

    @Override
    public void onTerminalCursorStateChange(boolean state) {
    }

    @Override
    public Integer getTerminalCursorStyle() {
        return 0; // block cursor
    }

    @Override
    public void setTerminalShellPid(TerminalSession session, int pid) {
    }

    @Override
    public void logError(String tag, String message) {
        Log.e(TAG, message);
    }

    @Override
    public void logWarn(String tag, String message) {
        Log.w(TAG, message);
    }

    @Override
    public void logInfo(String tag, String message) {
        Log.i(TAG, message);
    }

    @Override
    public void logDebug(String tag, String message) {
        Log.d(TAG, message);
    }

    @Override
    public void logVerbose(String tag, String message) {
        Log.v(TAG, message);
    }

    @Override
    public void logStackTraceWithMessage(String tag, String message, Exception e) {
        Log.e(TAG, message + "\n" + Log.getStackTraceString(e));
    }

    @Override
    public void logStackTrace(String tag, Exception e) {
        Log.e(TAG, Log.getStackTraceString(e));
    }

    // ---------------------------------------------------------------------
    // TerminalViewClient
    // ---------------------------------------------------------------------

    @Override
    public float onScale(float scale) {
        return 1.0f; // pinch-to-zoom disabled for v1
    }

    @Override
    public void onSingleTapUp(MotionEvent e) {
        mTerminalView.requestFocus();
        showKeyboard();
    }

    @Override
    public boolean shouldBackButtonBeMappedToEscape() {
        return false;
    }

    @Override
    public boolean shouldEnforceCharBasedInput() {
        return false;
    }

    @Override
    public boolean shouldUseCtrlSpaceWorkaround() {
        return false;
    }

    @Override
    public boolean isTerminalViewSelected() {
        return true;
    }

    @Override
    public void copyModeChanged(boolean copyMode) {
    }

    @Override
    public boolean onKeyDown(int keyCode, KeyEvent e, TerminalSession session) {
        return false;
    }

    @Override
    public boolean onKeyUp(int keyCode, KeyEvent e) {
        return false;
    }

    @Override
    public boolean onLongPress(MotionEvent event) {
        return false;
    }

    @Override
    public boolean readControlKey() {
        boolean pressed = mCtrlSticky;
        if (pressed) {
            mCtrlSticky = false;
            mExtraKeys.setCtrlActive(false);
        }
        return pressed;
    }

    @Override
    public boolean readAltKey() {
        return false;
    }

    @Override
    public boolean readShiftKey() {
        return false;
    }

    @Override
    public boolean readFnKey() {
        return false;
    }

    @Override
    public boolean onCodePoint(int codePoint, boolean ctrlDown, TerminalSession session) {
        return false;
    }

    @Override
    public void onEmulatorSet() {
        mTerminalView.onScreenUpdated();
    }
}
