package com.meir.keypadsender;

import android.app.Activity;
import android.content.Context;
import android.content.Intent;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.telephony.PhoneStateListener;
import android.telephony.TelephonyManager;
import android.text.Editable;
import android.text.TextWatcher;
import android.view.KeyEvent;
import android.view.View;
import android.view.ViewGroup;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.EditText;
import android.widget.RadioButton;
import android.widget.RadioGroup;
import android.widget.TextView;
import android.widget.Toast;

public class MainActivity extends Activity {

    private EditText input;
    private TextView preview;
    private TextView warn;
    private TextView status;
    private RadioGroup extGroup;
    private Button extPicker;
    private int extSel = 0;

    private final Handler handler = new Handler(Looper.getMainLooper());
    private final Runnable refreshRunnable = new Runnable() {
        @Override public void run() { refreshStatus(); }
    };
    private PhoneStateListener listener;
    private boolean pendingSend;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        ThemeUtil.applyTheme(this);
        super.onCreate(savedInstanceState);
        setContentView(R.layout.activity_main);

        input = (EditText) findViewById(R.id.input);
        preview = (TextView) findViewById(R.id.preview);
        warn = (TextView) findViewById(R.id.warn);
        status = (TextView) findViewById(R.id.status);
        extGroup = (RadioGroup) findViewById(R.id.ext_group);
        extPicker = (Button) findViewById(R.id.ext_spinner);
        Button send = (Button) findViewById(R.id.btn_send);
        View settings = findViewById(R.id.btn_settings);
        View history = findViewById(R.id.btn_history);
        Button clear = (Button) findViewById(R.id.btn_clear);

        buildExtButtons();

        // שחזור הטקסט האחרון (גם אחרי שהמערכת סגרה את האפליקציה ברקע)
        String draft = Prefs.getDraft(this);
        if (draft.length() > 0) {
            input.setText(draft);
            input.setSelection(draft.length());
        }

        input.addTextChangedListener(new TextWatcher() {
            @Override public void beforeTextChanged(CharSequence s, int a, int b, int c) {}
            @Override public void onTextChanged(CharSequence s, int a, int b, int c) {}
            @Override public void afterTextChanged(Editable s) {
                updatePreview(s.toString());
                Prefs.setDraft(MainActivity.this, s.toString());
            }
        });
        updatePreview(input.getText().toString());

        send.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { trySend(); }
        });
        settings.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { openSettings(); }
        });
        history.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) {
                startActivityForResult(new Intent(MainActivity.this, HistoryActivity.class), REQ_HISTORY);
            }
        });
        clear.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) {
                input.setText("");
                input.requestFocus();
            }
        });

        gotoCall = findViewById(R.id.btn_goto_call);
        gotoCall.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { gotoActiveCall(); }
        });

        // פוקוס התחלתי: שדה הטקסט (הפעולה הנפוצה); השלוחה זמינה בחץ למעלה
        input.requestFocus();
    }

    private View gotoCall;

    /** מעלה את מסך השיחה הפעילה לחזית (TelecomManager, ואם אין/לא עבד - רוט עם וידוא). */
    private void gotoActiveCall() {
        if (CallTracker.status(this) == CallTracker.Status.IDLE) {
            Toast.makeText(this, R.string.toast_no_active_call, Toast.LENGTH_SHORT).show();
            return;
        }
        final Context app = getApplicationContext();
        final boolean root = Prefs.useRoot(this);
        new Thread(new Runnable() {
            @Override public void run() {
                if (!root) {
                    if (!CallScreen.moveCallTaskToFront(app)) CallScreen.showViaTelecom(app);
                    return;
                }
                RootShell sh = RootShell.open();
                if (sh == null) { CallScreen.showViaTelecom(app); return; }
                try {
                    if (!CallScreen.bringToFront(app, sh)) {
                        runOnUiThread(new Runnable() {
                            @Override public void run() {
                                Toast.makeText(MainActivity.this, R.string.toast_call_screen_not_found,
                                        Toast.LENGTH_LONG).show();
                            }
                        });
                    }
                } catch (Exception ignored) {
                } finally {
                    sh.close();
                }
            }
        }, "goto-call").start();
    }

    /** חזור במסך הראשי = יציאה מהאפליקציה (למסך הבית), לא חזרה למסך קודם. */
    @Override
    public void onBackPressed() {
        finish();
        Intent home = new Intent(Intent.ACTION_MAIN);
        home.addCategory(Intent.CATEGORY_HOME);
        home.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
        startActivity(home);
    }

    private static final int REQ_HISTORY = 77;

    @Override
    protected void onActivityResult(int requestCode, int resultCode, Intent data) {
        super.onActivityResult(requestCode, resultCode, data);
        if (requestCode == REQ_HISTORY && resultCode == RESULT_OK && data != null) {
            String t = data.getStringExtra(HistoryActivity.EXTRA_TEXT);
            if (t != null) {
                input.setText(t);
                input.setSelection(t.length());
                input.requestFocus();
            }
        }
    }

    private void openSettings() {
        startActivity(new Intent(this, SettingsActivity.class));
    }

    /** חזור בחלונית טקסט = מחיקה (רק בשדה ריק יוצאים); מקש תפריט = הגדרות. */
    @Override
    public boolean dispatchKeyEvent(KeyEvent ev) {
        if (KeyUtil.backAsDelete(this, ev)) return true;
        if (ev.getKeyCode() == KeyEvent.KEYCODE_MENU) {
            if (ev.getAction() == KeyEvent.ACTION_DOWN && ev.getRepeatCount() == 0) openSettings();
            return true;
        }
        return super.dispatchKeyEvent(ev);
    }

    @Override
    protected void onResume() {
        super.onResume();
        buildExtButtons(); // ההגדרות ייתכן ששונו
        refreshStatus();
        startListening();
    }

    @Override
    protected void onPause() {
        stopListening();
        super.onPause();
    }

    /** בונה את כפתורי הבחירה לפי ההגדרות (כמות, כותרות). עד 4 - בשורה; יותר - בעמודה. */
    private void buildExtButtons() {
        extGroup.setOnCheckedChangeListener(null);
        // clearCheck לפני ההסרה: אחרת RadioGroup זוכר את ה-id הישן (rb_ext1 קבוע), וכשהכפתור
        // החדש עם אותו id נוסף ומסומן - הוא מבטל את הסימון שלו בעצמו ("שום מקש לא מסומן")
        extGroup.clearCheck();
        extGroup.removeAllViews();
        int count = Prefs.getExtCount(this);
        boolean horizontal = count <= 4;
        View gotoCall = findViewById(R.id.btn_goto_call);
        if (!horizontal) {
            extGroup.setVisibility(View.GONE);
            extPicker.setVisibility(View.VISIBLE);
            buildExtSpinner(count);
            gotoCall.setNextFocusDownId(R.id.ext_spinner);
            input.setNextFocusUpId(R.id.ext_spinner);
            updatePreview(input.getText().toString());
            return;
        }
        extPicker.setVisibility(View.GONE);
        extGroup.setVisibility(View.VISIBLE);
        gotoCall.setNextFocusDownId(R.id.rb_ext1);
        extGroup.setOrientation(RadioGroup.HORIZONTAL);
        int sel = Prefs.getExt(this);
        final int[] ids = new int[count];
        for (int i = 1; i <= count; i++) {
            RadioButton rb = new RadioButton(this);
            rb.setId(i == 1 ? R.id.rb_ext1 : View.generateViewId());
            ids[i - 1] = rb.getId();
            rb.setText(Prefs.getExtTitle(this, i));
            rb.setTextSize(12);
            rb.setMinHeight((int) (40 * getResources().getDisplayMetrics().density));
            rb.setTextColor(ThemeUtil.resolveColor(this, R.attr.colorTextPrimary));
            RadioGroup.LayoutParams lp = horizontal
                    ? new RadioGroup.LayoutParams(0, RadioGroup.LayoutParams.WRAP_CONTENT, 1f)
                    : new RadioGroup.LayoutParams(RadioGroup.LayoutParams.MATCH_PARENT,
                            RadioGroup.LayoutParams.WRAP_CONTENT);
            rb.setLayoutParams(lp);
            if (horizontal || i == 1) rb.setNextFocusUpId(R.id.btn_goto_call);
            if (horizontal || i == count) rb.setNextFocusDownId(R.id.input);
            extGroup.addView(rb);
        }
        // הסימון נעשה אחרי שכל הכפתורים נוספו, לפי הבחירה השמורה (תמיד אחד מסומן)
        extGroup.check(ids[Math.max(1, Math.min(count, sel)) - 1]);
        input.setNextFocusUpId(R.id.rb_ext1);
        updatePreview(input.getText().toString());
        extGroup.setOnCheckedChangeListener(new RadioGroup.OnCheckedChangeListener() {
            @Override public void onCheckedChanged(RadioGroup group, int checkedId) {
                Prefs.setExt(MainActivity.this, selectedExt());
                updatePreview(input.getText().toString());
                refreshStatus();
            }
        });
    }

    /** יותר מ-4 שלוחות: כפתור אחד בשורה שפותח חלון בחירה בעיצוב האפליקציה. */
    private void buildExtSpinner(final int count) {
        if (extSel < 1 || extSel > count) extSel = Math.min(Math.max(Prefs.getExt(this), 1), count);
        updateExtButton();
        extPicker.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { showExtDialog(count); }
        });
    }

    private void updateExtButton() {
        extPicker.setText(getString(R.string.label_ext) + " " + extSel + " · "
                + Prefs.getExtTitle(this, extSel) + "  ▾");
    }

    private int themeRes(int attr) {
        android.util.TypedValue tv = new android.util.TypedValue();
        getTheme().resolveAttribute(attr, tv, true);
        return tv.resourceId;
    }

    private void showExtDialog(int count) {
        final android.app.Dialog dlg = new android.app.Dialog(this);
        dlg.requestWindowFeature(android.view.Window.FEATURE_NO_TITLE);
        float d = getResources().getDisplayMetrics().density;
        int pad = (int) (6 * d);
        ScrollView sv = new ScrollView(this);
        sv.setBackgroundColor(ThemeUtil.resolveColor(this, R.attr.colorBgMain));
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setPadding(pad, pad, pad, pad);
        sv.addView(box);
        Button selected = null;
        for (int i = 1; i <= count; i++) {
            final int n = i;
            Button b = new Button(this);
            b.setBackgroundResource(themeRes(i == extSel ? R.attr.bgBtnFilled : R.attr.bgBtnTonal));
            b.setTextColor(ThemeUtil.resolveColor(this,
                    i == extSel ? R.attr.colorOnAccent : R.attr.colorTextPrimary));
            b.setText(n + " · " + Prefs.getExtTitle(this, n));
            b.setTextSize(15);
            b.setMinHeight(0);
            b.setMinimumHeight((int) (40 * d));
            b.setAllCaps(false);
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            lp.setMargins(0, pad / 2, 0, pad / 2);
            b.setLayoutParams(lp);
            b.setOnClickListener(new View.OnClickListener() {
                @Override public void onClick(View v) {
                    extSel = n;
                    Prefs.setExt(MainActivity.this, n);
                    updateExtButton();
                    updatePreview(input.getText().toString());
                    refreshStatus();
                    dlg.dismiss();
                }
            });
            box.addView(b);
            if (i == extSel) selected = b;
        }
        dlg.setContentView(sv);
        dlg.getWindow().setLayout(ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT);
        dlg.show();
        if (selected != null) selected.requestFocus();
    }

    private int selectedExt() {
        if (extPicker.getVisibility() == View.VISIBLE) return extSel;
        int id = extGroup.getCheckedRadioButtonId();
        for (int i = 0; i < extGroup.getChildCount(); i++) {
            if (extGroup.getChildAt(i).getId() == id) return i + 1;
        }
        return 1;
    }

    private void updatePreview(String text) {
        String map = Prefs.getLetterMap(this);
        preview.setText(KeypadEncoder.encodeBody(text, map) + Prefs.getExtSuffix(this, selectedExt()));
        String bad = KeypadEncoder.findUnsupported(text, map);
        warn.setText(bad.length() == 0 ? "" : getString(R.string.warn_unsupported, bad));
    }

    // ---- מצב שיחה ----
    @SuppressWarnings("deprecation")
    private void startListening() {
        if (listener != null || !PermissionUtil.hasAll(this, PermissionUtil.ALL)) return;
        TelephonyManager tm = (TelephonyManager) getSystemService(Context.TELEPHONY_SERVICE);
        if (tm == null) return;
        listener = new PhoneStateListener() {
            @Override public void onCallStateChanged(int state, String incomingNumber) {
                // ה-receiver הסטטי מעדכן את CallTracker; נותנים לו רגע לפני הרענון
                handler.removeCallbacks(refreshRunnable);
                handler.postDelayed(refreshRunnable, 600);
            }
        };
        tm.listen(listener, PhoneStateListener.LISTEN_CALL_STATE);
    }

    @SuppressWarnings("deprecation")
    private void stopListening() {
        handler.removeCallbacks(refreshRunnable);
        if (listener == null) return;
        TelephonyManager tm = (TelephonyManager) getSystemService(Context.TELEPHONY_SERVICE);
        if (tm != null) tm.listen(listener, PhoneStateListener.LISTEN_NONE);
        listener = null;
    }

    private void refreshStatus() {
        if (!PermissionUtil.hasAll(this, PermissionUtil.ALL)) {
            status.setText(R.string.status_need_permission);
            return;
        }
        String number = Prefs.effectiveNumber(this, selectedExt());
        if (number.length() == 0) {
            status.setText(R.string.status_no_number);
            return;
        }
        switch (CallTracker.status(this)) {
            case IN_CALL_TARGET: status.setText(R.string.status_in_target); break;
            case IN_CALL_OTHER: status.setText(R.string.status_in_other); break;
            case IN_CALL_UNKNOWN: status.setText(R.string.status_in_unknown); break;
            default: status.setText(getString(R.string.status_idle, number,
                    Prefs.getExtTitle(this, selectedExt()))); break;
        }
    }

    // ---- שליחה ----
    /** הטקסט המקודד (לפי מפת האותיות) בלי סיומת. */
    private String encodedText() {
        return KeypadEncoder.encodeBody(input.getText().toString(), Prefs.getLetterMap(this));
    }

    /** מה שנשלח בפועל אחרי הרצף: הטקסט המקודד + הסיומת של הכפתור הנבחר. */
    private String fullBody() {
        return encodedText() + Prefs.getExtSuffix(this, selectedExt());
    }

    private void trySend() {
        if (encodedText().length() == 0) { // אין מה לשלוח
            Toast.makeText(this, R.string.toast_empty, Toast.LENGTH_SHORT).show();
            return;
        }
        Prefs.addHistory(this, input.getText().toString());
        // מבקשים את כל ההרשאות מראש; אם נדחו - לא שולחים כלל (אין נתיב גיבוי ידני)
        if (!PermissionUtil.hasAll(this, PermissionUtil.ALL)) {
            pendingSend = true;
            PermissionUtil.requestAll(this, PermissionUtil.ALL);
            return;
        }
        doSend();
    }

    private void doSend() {
        int ext = selectedExt();
        String number = Prefs.effectiveNumber(this, ext);
        String body = fullBody();
        String seq = Prefs.getExtSeq(this, ext);
        if (number.length() == 0) {
            Toast.makeText(this, R.string.toast_no_number, Toast.LENGTH_LONG).show();
            startActivity(new Intent(this, SettingsActivity.class));
            return;
        }
        switch (CallTracker.status(this)) {
            case IDLE: {
                boolean root = Prefs.useRoot(this);
                boolean ads = Prefs.isAdsLine(this);
                if (!root && ads) {
                    Toast.makeText(this, R.string.toast_ads_need_root, Toast.LENGTH_LONG).show();
                }
                SeqUtil.Script adsScript = root && ads ? SeqUtil.toAdsScript(seq, body) : null;
                if (!root || Prefs.useDtmfDial(this)) {
                    // חיוג צלילי אמיתי: המערכת שולחת את הצלילים לקו אחרי שהשיחה נענתה
                    // (בלי הקלדה על המסך, גם כשהמסך כבוי). בקו עם פרסומות נחייג רק עד השלוחה.
                    int same = Prefs.getSameKeyGapMs(this);
                    String dial = adsScript != null
                            ? Dialer.buildDtmfString(number, SeqUtil.adsHead(seq), "", 0)
                            : Dialer.buildDtmfString(number, seq, body, same);
                    CallTracker.onAppDial(this, number);
                    if (!Dialer.dial(this, dial)) {
                        Toast.makeText(this, R.string.toast_airplane, Toast.LENGTH_LONG).show();
                        break;
                    }
                    Toast.makeText(this, R.string.toast_dtmf_dialing, Toast.LENGTH_SHORT).show();
                    Dialer.warnIfNotCalling(this);
                    if (adsScript != null) {
                        // הראש (השלוחה) נשלח בחיוג; השירות ממתין למענה, ואז מבקש אישור לשאר
                        InCallSendService.startAdsAfterDial(this, adsScript.parts, adsScript.delays,
                                adsScript.confirmAfter);
                    }
                    break;
                }
                // רוט בלי חיוג צלילי: מחייגים את המספר בלבד ואחר כך מזריקים את ההקשות דרך מסך השיחה
                CallTracker.onAppDial(this, number);
                if (!Dialer.dial(this, number.replaceAll("[\\s-]", ""))) {
                    Toast.makeText(this, R.string.toast_airplane, Toast.LENGTH_LONG).show();
                } else {
                    SeqUtil.Script sc = adsScript;
                    if (sc == null) sc = SeqUtil.toScript(seq, body);
                    InCallSendService.startScripted(this, sc.parts, sc.delays, sc.confirmAfter);
                }
                break;
            }
            case IN_CALL_TARGET:
                if (!CallTracker.activeMatches(this, number)) { // שיחה עם קו אחר מהכפתור הנבחר
                    Toast.makeText(this, R.string.toast_other_call, Toast.LENGTH_LONG).show();
                    break;
                }
                // כבר בשיחה עם הקו: לא מחייגים ולא שולחים רצף - רק הטקסט
                SeqUtil.Script sc = SeqUtil.toScript("", body); // הסיומת יכולה לכלול פסיקים (המתנה)
                InCallSendService.startParts(this, sc.parts, sc.delays);
                break;
            case IN_CALL_OTHER:
                Toast.makeText(this, R.string.toast_other_call, Toast.LENGTH_LONG).show();
                break;
            default:
                Toast.makeText(this, R.string.toast_unknown_call, Toast.LENGTH_LONG).show();
                break;
        }
    }

    @Override
    public void onRequestPermissionsResult(int requestCode, String[] permissions, int[] grantResults) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults);
        if (requestCode != PermissionUtil.REQUEST_CODE) return;
        boolean granted = PermissionUtil.hasAll(this, PermissionUtil.ALL);
        if (granted) {
            startListening();
            refreshStatus();
            if (pendingSend) doSend();
        } else if (pendingSend) {
            Toast.makeText(this, R.string.toast_no_permission, Toast.LENGTH_LONG).show();
        }
        pendingSend = false;
    }
}
