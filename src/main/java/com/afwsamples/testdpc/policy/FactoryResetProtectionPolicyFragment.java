/*
 * Copyright (C) 2020 The Android Open Source Project
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *      http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */

package com.afwsamples.testdpc.policy;

import android.app.Activity;
import android.app.AlertDialog;
import android.app.Fragment;
import android.app.admin.DevicePolicyManager;
import android.app.admin.FactoryResetProtectionPolicy;
import android.content.ClipData;
import android.content.ClipDescription;
import android.content.ClipboardManager;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.graphics.Typeface;
import android.os.Build;
import android.os.Build.VERSION_CODES;
import android.os.Bundle;
import android.os.PersistableBundle;
import android.os.UserManager;
import android.text.InputType;
import android.text.TextUtils;
import android.util.Log;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import android.widget.Button;
import android.widget.CheckBox;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.TextView;
import android.widget.Toast;
import androidx.annotation.RequiresApi;
import androidx.annotation.StringRes;
import com.afwsamples.testdpc.DeviceAdminReceiver;
import com.afwsamples.testdpc.R;
import com.afwsamples.testdpc.policy.selfcontrol.SelfControlDialogUi;
import com.afwsamples.testdpc.policy.selfcontrol.SelfControlManager;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Date;
import java.util.List;
import java.util.Locale;

/**
 * Modern, safety-hardened configuration UI for Android Enterprise Factory Reset Protection (EFRP).
 */
@RequiresApi(api = VERSION_CODES.R)
public class FactoryResetProtectionPolicyFragment extends Fragment {

  private static final String TAG = "FrpPolicyFragment";
  private static final int GOOGLE_ACCOUNT_ID_LENGTH = 21;

  private DevicePolicyManager mDevicePolicyManager;
  private ComponentName mAdminComponentName;

  private final List<String> mAccounts = new ArrayList<>();
  private boolean mEnabled;
  private boolean mUnsupportedHardware;

  private LinearLayout mBodyContainer;
  private LinearLayout mAccountsContainer;
  private LinearLayout mStatusBannerSlot;
  private LinearLayout mSwitchSlot;
  private TextView mKitStatusTv;

  @Override
  public void onCreate(Bundle savedInstanceState) {
    mDevicePolicyManager =
        (DevicePolicyManager) getActivity().getSystemService(Context.DEVICE_POLICY_SERVICE);
    mAdminComponentName = DeviceAdminReceiver.getComponentName(getActivity());
    super.onCreate(savedInstanceState);
    Activity activity = getActivity();
    if (activity != null && activity.getActionBar() != null) {
      activity.getActionBar().setTitle(R.string.factory_reset_protection_policy);
    }
  }

  @Override
  public View onCreateView(
      LayoutInflater inflater, final ViewGroup container, Bundle savedInstanceState) {
    super.onCreateView(inflater, container, savedInstanceState);
    Activity activity = getActivity();
    SelfControlDialogUi.ScrollContainer sc = SelfControlDialogUi.createScrollContainer(activity);
    sc.scrollView.setBackgroundColor(0xFFF1F5F9);
    mBodyContainer = sc.body;

    // 1. Real Enterprise Danger Banner
    mBodyContainer.addView(
        SelfControlDialogUi.createDangerBanner(
            activity,
            "🚨 REAL ENTERPRISE HARDWARE LOCKOUT — NOT A STANDARD WARNING",
            "• Enterprise FRP overrides standard Android lockscreen FRP.\n"
                + "• After a bootloader/recovery wipe, Android Setup Wizard will REFUSE your screen lock PIN/pattern and will ONLY accept a Google Account whose 21-digit numeric Subject ID is saved below.\n"
                + "• Long-Term Storage Hazard: If you put this device away and forget both your Screen Lock PIN and the Google email/password + 2FA for these IDs, the device becomes PERMANENTLY BRICKED."));

    mStatusBannerSlot = new LinearLayout(activity);
    mStatusBannerSlot.setOrientation(LinearLayout.VERTICAL);
    mBodyContainer.addView(mStatusBannerSlot);

    // 2. Accounts section
    mBodyContainer.addView(
        SelfControlDialogUi.createSectionLabel(
            activity, "ALLOWED RECOVERY GOOGLE ACCOUNTS (21-DIGIT ID + EMAIL LABEL)"));

    mAccountsContainer = new LinearLayout(activity);
    mAccountsContainer.setOrientation(LinearLayout.VERTICAL);
    mBodyContainer.addView(mAccountsContainer);

    mBodyContainer.addView(
        SelfControlDialogUi.createActionCard(
            activity,
            "➕ Add Google Recovery Account (21-Digit ID)",
            "Bind an ID with a readable email label + double-entry verification",
            false,
            this::createAddAccountDialog));

    // 3. Policy Activation Switch
    mBodyContainer.addView(
        SelfControlDialogUi.createSectionLabel(activity, "POLICY STATUS & ACTIVATION"));
    mSwitchSlot = new LinearLayout(activity);
    mSwitchSlot.setOrientation(LinearLayout.VERTICAL);
    mBodyContainer.addView(mSwitchSlot);

    // 4. Off-device Emergency Recovery Sheet
    mBodyContainer.addView(
        SelfControlDialogUi.createSectionLabel(
            activity, "OFF-DEVICE EMERGENCY RECOVERY KIT (PIN + ACCOUNT + LOCKBOX)"));

    LinearLayout kitCard = new LinearLayout(activity);
    kitCard.setOrientation(LinearLayout.VERTICAL);
    kitCard.setBackground(
        SelfControlDialogUi.makeCardDrawable(
            SelfControlDialogUi.BANNER_WARN_BG,
            SelfControlDialogUi.BANNER_WARN_BORDER,
            12,
            1,
            activity));
    int p = SelfControlDialogUi.dp(activity, 14);
    kitCard.setPadding(p, SelfControlDialogUi.dp(activity, 12), p, SelfControlDialogUi.dp(activity, 12));
    LinearLayout.LayoutParams klp =
        new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
    klp.bottomMargin = SelfControlDialogUi.dp(activity, 12);
    kitCard.setLayoutParams(klp);

    TextView kitTitle = new TextView(activity);
    kitTitle.setText("📄 Protect Against Forgetting PIN + EFRP After Storage");
    kitTitle.setTextSize(14f);
    kitTitle.setTypeface(null, Typeface.BOLD);
    kitTitle.setTextColor(SelfControlDialogUi.BANNER_WARN_TITLE);
    kitCard.addView(kitTitle);

    mKitStatusTv = new TextView(activity);
    mKitStatusTv.setTextSize(12.5f);
    mKitStatusTv.setTextColor(SelfControlDialogUi.TEXT_SECONDARY);
    mKitStatusTv.setPadding(
        0, SelfControlDialogUi.dp(activity, 4), 0, SelfControlDialogUi.dp(activity, 10));
    kitCard.addView(mKitStatusTv);

    kitCard.addView(
        SelfControlDialogUi.createStyledButton(
            activity,
            "📄 Build & Export Off-Device Recovery Sheet…",
            false,
            false,
            this::showRecoverySheetGeneratorDialog));
    mBodyContainer.addView(kitCard);

    // 5. Save / Clear Action Row
    LinearLayout btnRow = new LinearLayout(activity);
    btnRow.setOrientation(LinearLayout.HORIZONTAL);
    LinearLayout.LayoutParams brLp =
        new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
    brLp.topMargin = SelfControlDialogUi.dp(activity, 4);
    brLp.bottomMargin = SelfControlDialogUi.dp(activity, 18);
    btnRow.setLayoutParams(brLp);

    Button clearBtn =
        SelfControlDialogUi.createStyledButton(
            activity, "Clear Policy", false, true, this::confirmClearPolicy);
    LinearLayout.LayoutParams cLp =
        new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
    cLp.rightMargin = SelfControlDialogUi.dp(activity, 8);
    clearBtn.setLayoutParams(cLp);

    Button saveBtn =
        SelfControlDialogUi.createStyledButton(
            activity, "Save FRP Policy", true, true, this::handleSavePolicyClick);
    LinearLayout.LayoutParams sLp =
        new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1.3f);
    saveBtn.setLayoutParams(sLp);

    btnRow.addView(clearBtn);
    btnRow.addView(saveBtn);
    mBodyContainer.addView(btnRow);

    loadPolicyFromSystem();
    renderDynamicSections();
    return sc.scrollView;
  }

  private void loadPolicyFromSystem() {
    mAccounts.clear();
    mEnabled = false;
    mUnsupportedHardware = false;

    FactoryResetProtectionPolicy policy = null;
    try {
      policy = mDevicePolicyManager.getFactoryResetProtectionPolicy(mAdminComponentName);
    } catch (Exception e) {
      mUnsupportedHardware = true;
      Log.e(TAG, "Factory reset protection policy is not supported on this device/ROM", e);
      Activity activity = getActivity();
      if (activity != null && !activity.isFinishing()) {
        new AlertDialog.Builder(activity)
            .setTitle("FRP Not Supported on This Device")
            .setIcon(android.R.drawable.ic_dialog_alert)
            .setMessage(
                "This device or emulator lacks the hardware Persistent Data Block service required for Enterprise Factory Reset Protection.\n\n("
                    + e.getMessage()
                    + ")")
            .setPositiveButton(android.R.string.ok, null)
            .show();
      }
    }
    if (policy != null) {
      mAccounts.addAll(policy.getFactoryResetProtectionAccounts());
      mEnabled = policy.isFactoryResetProtectionEnabled();
    }
  }

  private void renderDynamicSections() {
    Activity activity = getActivity();
    if (activity == null) {
      return;
    }

    mStatusBannerSlot.removeAllViews();
    if (mUnsupportedHardware) {
      mStatusBannerSlot.addView(
          SelfControlDialogUi.createWarnBanner(
              activity,
              "⚠️ Hardware Unsupported",
              "Your ROM/device reported no Persistent Data Block support."));
    } else if (mEnabled) {
      mStatusBannerSlot.addView(
          SelfControlDialogUi.createDangerBanner(
              activity,
              "🔴 Enterprise FRP Currently ARMED (" + mAccounts.size() + " account ID(s))",
              "Remember: Before putting this phone into long-term drawer storage, disable EFRP & Block Factory Reset OR confirm your off-device Recovery Sheet is safely stored."));
    } else {
      mStatusBannerSlot.addView(
          SelfControlDialogUi.createInfoBanner(
              activity,
              "⚪ Enterprise FRP Currently Disabled",
              "Standard Android lockscreen/Google account rules apply until you add verified 21-digit IDs and save Enabled = ON."));
    }

    mAccountsContainer.removeAllViews();
    if (mAccounts.isEmpty()) {
      mAccountsContainer.addView(
          SelfControlDialogUi.createBannerCard(
              activity,
              SelfControlDialogUi.CARD_BG_WHITE,
              SelfControlDialogUi.CARD_BORDER,
              SelfControlDialogUi.TEXT_MUTED,
              "No Recovery Account IDs Added",
              "Tap 'Add Google Recovery Account' below to attach an email-labeled 21-digit ID."));
    } else {
      for (int i = 0; i < mAccounts.size(); i++) {
        final int pos = i;
        final String accountId = mAccounts.get(i);
        String label = SelfControlManager.getEfrpAccountLabel(activity, accountId);
        String title =
            TextUtils.isEmpty(label) ? "⚠️ Unlabeled Google Account ID" : ("📧 " + label);
        String sub =
            "21-digit ID: "
                + accountId
                + "\nTap card to edit email label • Long-press or tap Remove below";

        LinearLayout card = new LinearLayout(activity);
        card.setOrientation(LinearLayout.VERTICAL);
        card.setBackground(
            SelfControlDialogUi.makeCardDrawable(
                SelfControlDialogUi.CARD_BG_WHITE,
                TextUtils.isEmpty(label)
                    ? SelfControlDialogUi.BANNER_WARN_BORDER
                    : SelfControlDialogUi.CARD_BORDER,
                12,
                1,
                activity));
        int p = SelfControlDialogUi.dp(activity, 13);
        card.setPadding(p, SelfControlDialogUi.dp(activity, 11), p, SelfControlDialogUi.dp(activity, 11));
        LinearLayout.LayoutParams clp =
            new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        clp.bottomMargin = SelfControlDialogUi.dp(activity, 8);
        card.setLayoutParams(clp);

        TextView tTv = new TextView(activity);
        tTv.setText(title);
        tTv.setTextSize(14.5f);
        tTv.setTypeface(null, Typeface.BOLD);
        tTv.setTextColor(SelfControlDialogUi.TEXT_PRIMARY);
        card.addView(tTv);

        TextView sTv = new TextView(activity);
        sTv.setText("21-digit ID: " + accountId + "  (Tap to set/edit email label)");
        sTv.setTextSize(12.5f);
        sTv.setTextColor(SelfControlDialogUi.TEXT_SECONDARY);
        sTv.setPadding(0, SelfControlDialogUi.dp(activity, 3), 0, SelfControlDialogUi.dp(activity, 8));
        card.addView(sTv);

        card.setOnClickListener(v -> promptEditEmailLabel(accountId));

        Button removeBtn =
            SelfControlDialogUi.createStyledButton(
                activity,
                "Remove ID",
                false,
                true,
                () -> {
                  mAccounts.remove(pos);
                  renderDynamicSections();
                });
        card.addView(removeBtn);
        mAccountsContainer.addView(card);
      }
    }

    mSwitchSlot.removeAllViews();
    mSwitchSlot.addView(
        SelfControlDialogUi.createSwitchCard(
            activity,
            mEnabled ? "Enterprise FRP: ENABLED" : "Enterprise FRP: DISABLED",
            mEnabled
                ? "Wiping from bootloader/recovery will lock device to the IDs above."
                : "Tap to enable hardware FRP (requires saving via button below).",
            mEnabled,
            (sw, desired) -> {
              if (desired && mAccounts.isEmpty()) {
                sw.setChecked(false);
                Toast.makeText(
                        activity,
                        "Add at least one verified 21-digit Google Account ID first.",
                        Toast.LENGTH_LONG)
                    .show();
                return;
              }
              mEnabled = desired;
              renderDynamicSections();
            }));

    boolean kitExported = SelfControlManager.isEfrpRecoveryKitExported(activity);
    mKitStatusTv.setText(
        (kitExported
                ? "✅ Recovery Sheet previously exported (rebuild anytime after adding/changing accounts or PIN).\n"
                : "⚠️ Not exported yet — save your EFRP Email + 21-digit ID + Screen Lock PIN off this phone BEFORE enabling EFRP or storing the phone.\n")
            + "Reminder: Your Screen Lock PIN stays ONLY in the exported off-device sheet and is NEVER saved inside CoreDPC or auto-backups.");
  }

  private void promptEditEmailLabel(String accountId) {
    Activity activity = getActivity();
    if (activity == null || activity.isFinishing()) {
      return;
    }
    SelfControlDialogUi.ScrollContainer sc = SelfControlDialogUi.createScrollContainer(activity);
    List<String> deviceEmails = SelfControlManager.getSignedInGoogleEmails(activity);
    EditText labelInput =
        SelfControlDialogUi.createStyledInput(
            activity,
            "Associated Google email (e.g. mybackup@gmail.com)",
            SelfControlManager.getEfrpAccountLabel(activity, accountId));
    sc.body.addView(
        SelfControlDialogUi.createInfoBanner(
            activity,
            "Label 21-Digit ID: " + accountId,
            "Record which Google email owns this ID so you never forget which account unlocks this phone."));
    sc.body.addView(labelInput);

    if (!deviceEmails.isEmpty()) {
      sc.body.addView(
          SelfControlDialogUi.createSectionLabel(activity, "SIGNED-IN GOOGLE ACCOUNTS ON DEVICE"));
      for (String email : deviceEmails) {
        sc.body.addView(
            SelfControlDialogUi.createActionCard(
                activity,
                email,
                "Tap to use as label",
                false,
                () -> labelInput.setText(email)));
      }
    }

    new AlertDialog.Builder(activity)
        .setTitle("Edit Email Label")
        .setView(sc.scrollView)
        .setPositiveButton(
            "Save Label",
            (d, w) -> {
              SelfControlManager.setEfrpAccountLabel(
                  activity, accountId, labelInput.getText().toString().trim());
              renderDynamicSections();
            })
        .setNegativeButton(android.R.string.cancel, null)
        .show();
  }

  public void createAddAccountDialog() {
    Activity activity = getActivity();
    if (activity == null || activity.isFinishing()) {
      return;
    }
    SelfControlDialogUi.ScrollContainer sc = SelfControlDialogUi.createScrollContainer(activity);
    sc.body.addView(
        SelfControlDialogUi.createWarnBanner(
            activity,
            "How to Find & Verify Your 21-Digit Google ID",
            "Android EFRP rejects email strings—it requires your numeric 21-digit Google Subject ID.\n"
                + "• Android NEVER checks if a typed 21-digit ID belongs to you or even exists!\n"
                + "• How to get it safely: On any browser signed into that account, open Google People API Explorer (developers.google.com/people/api/rest/v1/people/get), call 'people/me', and copy the 21 digits after 'people/' (or from Google Contacts source / Play Console).\n"
                + "• Always confirm you know that account's password + 2FA backup codes."));

    List<String> deviceEmails = SelfControlManager.getSignedInGoogleEmails(activity);
    EditText emailInput =
        SelfControlDialogUi.createStyledInput(
            activity, "Email label for your records (e.g. me@gmail.com)", "");
    if (!deviceEmails.isEmpty()) {
      emailInput.setText(deviceEmails.get(0));
      sc.body.addView(
          SelfControlDialogUi.createSectionLabel(
              activity, "TAP TO PICK EMAIL LABEL FROM THIS DEVICE"));
      for (String email : deviceEmails) {
        sc.body.addView(
            SelfControlDialogUi.createActionCard(
                activity, email, "Use as email label", false, () -> emailInput.setText(email)));
      }
    }

    sc.body.addView(SelfControlDialogUi.createSectionLabel(activity, "EMAIL LABEL (REQUIRED)"));
    sc.body.addView(emailInput);

    sc.body.addView(
        SelfControlDialogUi.createSectionLabel(activity, "21-DIGIT GOOGLE ACCOUNT ID"));
    EditText idInput =
        SelfControlDialogUi.createStyledInput(activity, "Paste 21-digit ID (digits only)", "");
    idInput.setInputType(InputType.TYPE_CLASS_NUMBER);
    sc.body.addView(idInput);

    sc.body.addView(
        SelfControlDialogUi.createSectionLabel(activity, "RE-TYPE 21-DIGIT ID TO CONFIRM"));
    EditText confirmInput =
        SelfControlDialogUi.createStyledInput(activity, "Re-enter 21-digit ID exactly", "");
    confirmInput.setInputType(InputType.TYPE_CLASS_NUMBER);
    sc.body.addView(confirmInput);

    final AlertDialog dialog =
        new AlertDialog.Builder(activity)
            .setTitle(R.string.add_account)
            .setView(sc.scrollView)
            .setPositiveButton("Verify & Add", null)
            .setNegativeButton(android.R.string.cancel, null)
            .create();
    dialog.setOnShowListener(
        dialogInterface ->
            dialog
                .getButton(AlertDialog.BUTTON_POSITIVE)
                .setOnClickListener(
                    okButtonView -> {
                      String email = emailInput.getText().toString().trim();
                      String item = idInput.getText().toString().trim();
                      String confirm = confirmInput.getText().toString().trim();
                      if (TextUtils.isEmpty(email) || !email.contains("@")) {
                        Toast.makeText(
                                activity,
                                "Enter the associated Google email so you never forget which account this is.",
                                Toast.LENGTH_LONG)
                            .show();
                        return;
                      }
                      if (!isValidAccountId(item)) {
                        showToast(R.string.fail_to_add_account);
                        return;
                      }
                      if (!item.equals(confirm)) {
                        Toast.makeText(
                                activity,
                                "The two 21-digit ID entries do not match. Double-check carefully!",
                                Toast.LENGTH_LONG)
                            .show();
                        return;
                      }
                      if (!mAccounts.contains(item)) {
                        mAccounts.add(item);
                      }
                      SelfControlManager.setEfrpAccountLabel(activity, item, email);
                      renderDynamicSections();
                      dialog.dismiss();
                    }));
    dialog.show();
  }

  private void showRecoverySheetGeneratorDialog() {
    Activity activity = getActivity();
    if (activity == null || activity.isFinishing()) {
      return;
    }
    SelfControlDialogUi.ScrollContainer sc = SelfControlDialogUi.createScrollContainer(activity);
    sc.body.addView(
        SelfControlDialogUi.createInfoBanner(
            activity,
            "Off-Device Emergency Recovery Sheet",
            "Create a single printable/exportable text sheet for your Password Manager, another device, or a locked paper safe.\n\n"
                + "• Your Screen Lock PIN below is optional and ONLY held in memory to build this export—it is NEVER stored in CoreDPC or auto-backups."));

    sc.body.addView(
        SelfControlDialogUi.createSectionLabel(
            activity, "OPTIONAL: SCREEN LOCK PIN / PASSCODE HINT (NEVER STORED ON PHONE)"));
    EditText pinInput =
        SelfControlDialogUi.createStyledInput(
            activity, "Optional PIN / Password / Pattern note (leave blank to omit)", "");
    sc.body.addView(pinInput);

    sc.body.addView(
        SelfControlDialogUi.createSectionLabel(
            activity, "OPTIONAL: PARTNER / LOCKBOX LOCATION NOTE"));
    EditText lockboxInput =
        SelfControlDialogUi.createStyledInput(
            activity, "e.g. Emergency passcode saved in Bitwarden / Paper Safe", "");
    sc.body.addView(lockboxInput);

    new AlertDialog.Builder(activity)
        .setTitle("Generate Recovery Sheet")
        .setView(sc.scrollView)
        .setPositiveButton(
            "Share / Save Off-Device…",
            (d, w) -> {
              String sheet =
                  buildRecoverySheetText(
                      activity,
                      pinInput.getText().toString().trim(),
                      lockboxInput.getText().toString().trim());
              SelfControlManager.setEfrpRecoveryKitExported(activity, true);
              renderDynamicSections();

              Intent share = new Intent(Intent.ACTION_SEND);
              share.setType("text/plain");
              share.putExtra(
                  Intent.EXTRA_SUBJECT,
                  "CoreDPC Emergency Recovery Sheet (" + Build.MODEL + ")");
              share.putExtra(Intent.EXTRA_TEXT, sheet);
              startActivity(
                  Intent.createChooser(
                      share, "Save Recovery Sheet Off-Device (Password Mgr / Drive / Safe Note)"));
            })
        .setNeutralButton(
            "Copy to Clipboard",
            (d, w) -> {
              String sheet =
                  buildRecoverySheetText(
                      activity,
                      pinInput.getText().toString().trim(),
                      lockboxInput.getText().toString().trim());
              ClipboardManager cm =
                  (ClipboardManager) activity.getSystemService(Context.CLIPBOARD_SERVICE);
              if (cm != null) {
                ClipData clip = ClipData.newPlainText("CoreDPC Recovery Sheet", sheet);
                if (Build.VERSION.SDK_INT >= VERSION_CODES.TIRAMISU) {
                  PersistableBundle extras = new PersistableBundle();
                  extras.putBoolean(ClipDescription.EXTRA_IS_SENSITIVE, true);
                  clip.getDescription().setExtras(extras);
                }
                cm.setPrimaryClip(clip);
              }
              SelfControlManager.setEfrpRecoveryKitExported(activity, true);
              renderDynamicSections();
              Toast.makeText(
                      activity,
                      "Recovery Sheet copied — paste into a password manager or off-device note immediately.",
                      Toast.LENGTH_LONG)
                  .show();
            })
        .setNegativeButton(android.R.string.cancel, null)
        .show();
  }

  private String buildRecoverySheetText(Context context, String optionalPin, String lockboxNote) {
    StringBuilder sb = new StringBuilder();
    String ts = new SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.US).format(new Date());
    sb.append("=== COREDPC ENTERPRISE EMERGENCY RECOVERY SHEET ===\n");
    sb.append("Keep this OUTSIDE the protected device (Password Manager / Paper Safe / Trusted Partner).\n\n");
    sb.append("Device: ").append(Build.MANUFACTURER).append(" ").append(Build.MODEL).append("\n");
    sb.append("Generated: ").append(ts).append("\n\n");

    sb.append("--- 1. ENTERPRISE FRP (RESET RECOVERY ACCOUNTS) ---\n");
    sb.append("Status: ").append(mEnabled ? "ENABLED" : "DISABLED").append("\n");
    if (mAccounts.isEmpty()) {
      sb.append("Accounts: None configured yet\n");
    } else {
      for (String id : mAccounts) {
        String label = SelfControlManager.getEfrpAccountLabel(context, id);
        sb.append("• Email Label: ")
            .append(TextUtils.isEmpty(label) ? "(Unlabeled)" : label)
            .append(" | 21-Digit ID: ")
            .append(id)
            .append("\n");
      }
    }
    sb.append("IMPORTANT: After a factory reset, EFRP ONLY accepts the Google account(s) above + their password + 2FA backup codes (NOT your screen lock PIN).\n\n");

    sb.append("--- 2. DEVICE UNLOCK & PARTNER OVERRIDE ---\n");
    if (!TextUtils.isEmpty(optionalPin)) {
      sb.append("Screen Lock PIN / Passcode Note: ").append(optionalPin).append("\n");
    } else {
      sb.append("Screen Lock PIN / Passcode Note: [Write manually on paper before locking in drawer]\n");
    }
    sb.append("Accountability Partner Passcode Set: ")
        .append(SelfControlManager.hasPartnerPasscode(context) ? "YES" : "NO")
        .append("\n");
    if (!TextUtils.isEmpty(lockboxNote)) {
      sb.append("Lockbox / Partner Note: ").append(lockboxNote).append("\n");
    }
    sb.append("\n--- 3. BEFORE LONG-TERM STORAGE CHECKLIST ---\n");
    sb.append("Before putting this phone away in storage for weeks/months:\n");
    sb.append("[ ] Turn OFF 'Enterprise FRP' and 'Block Factory Reset'\n");
    sb.append("[ ] Confirm your Google 2FA backup codes & password work\n");
    sb.append("[ ] Confirm your Screen Lock PIN is recorded off-device\n");
    return sb.toString();
  }

  private boolean isEfrpWeakeningBlockedByCooldown(Activity activity) {
    int delayMin =
        SelfControlManager.getEffectiveDelayMinutesForAction(
            activity,
            SelfControlManager.ACTION_TYPE_SET_USER_RESTRICTION,
            UserManager.DISALLOW_FACTORY_RESET);
    if (delayMin > 0) {
      new AlertDialog.Builder(activity)
          .setTitle("Protected by Cooldown (" + delayMin + "m)")
          .setMessage(
              "Clearing or disabling Enterprise FRP is blocked while a Self-Control cooldown ("
                  + delayMin
                  + " min) or Baseline Safety Vault is active.\n\n"
                  + "Lower your cooldown delay to 0m in Self Control Settings (via Pending Changes) before disabling EFRP.")
          .setPositiveButton(android.R.string.ok, null)
          .show();
      return true;
    }
    return false;
  }

  private void confirmClearPolicy() {
    Activity activity = getActivity();
    if (activity == null || activity.isFinishing()) {
      return;
    }
    if (isEfrpWeakeningBlockedByCooldown(activity)) {
      return;
    }
    new AlertDialog.Builder(activity)
        .setTitle("Clear Enterprise FRP Policy?")
        .setMessage("Removes all Enterprise FRP accounts and disables hardware EFRP protection.")
        .setPositiveButton(
            "Clear EFRP",
            (d, w) -> {
              try {
                mDevicePolicyManager.setFactoryResetProtectionPolicy(mAdminComponentName, null);
                loadPolicyFromSystem();
                renderDynamicSections();
                showToast(R.string.cleared_factory_reset_protection_policy);
              } catch (Exception e) {
                Log.e(TAG, "Failed clearing FRP policy", e);
                Toast.makeText(
                        activity, "FRP not supported: " + e.getMessage(), Toast.LENGTH_LONG)
                    .show();
              }
            })
        .setNegativeButton(android.R.string.cancel, null)
        .show();
  }

  private void handleSavePolicyClick() {
    Activity activity = getActivity();
    if (activity == null || activity.isFinishing()) {
      return;
    }
    if (mEnabled && mAccounts.isEmpty()) {
      Toast.makeText(
              activity,
              "Cannot enable Enterprise FRP with zero accounts. Add an account ID first.",
              Toast.LENGTH_LONG)
          .show();
      return;
    }
    if (!mEnabled) {
      if (isEfrpWeakeningBlockedByCooldown(activity)) {
        return;
      }
      commitSavePolicy();
      return;
    }

    SelfControlDialogUi.ScrollContainer sc = SelfControlDialogUi.createScrollContainer(activity);
    boolean kitExported = SelfControlManager.isEfrpRecoveryKitExported(activity);
    StringBuilder accList = new StringBuilder();
    for (String id : mAccounts) {
      String label = SelfControlManager.getEfrpAccountLabel(activity, id);
      accList
          .append("• ")
          .append(TextUtils.isEmpty(label) ? "(Unlabeled)" : label)
          .append(" [")
          .append(id)
          .append("]\n");
    }
    sc.body.addView(
        SelfControlDialogUi.createDangerBanner(
            activity,
            "🚨 FINAL HARDWARE LOCKOUT CONFIRMATION",
            "This is NOT a soft warning—Enterprise FRP writes to persistent device storage.\n\n"
                + "Configured Unlock Account(s):\n"
                + accList
                + "\n"
                + (kitExported
                    ? "✅ Off-device Recovery Sheet recorded."
                    : "⚠️ You have NOT exported your Off-Device Recovery Sheet yet!")));

    CheckBox ackBox = new CheckBox(activity);
    ackBox.setText(
        "I verified the 21-digit IDs match Google Accounts I own (with password + 2FA), I know Screen Lock PIN alone CANNOT unlock EFRP after wipe, and I accept brick risk if forgotten.");
    ackBox.setTextSize(13f);
    ackBox.setTextColor(SelfControlDialogUi.TEXT_PRIMARY);
    sc.body.addView(ackBox);

    AlertDialog dlg =
        new AlertDialog.Builder(activity)
            .setTitle("Confirm Enabling Enterprise FRP")
            .setView(sc.scrollView)
            .setPositiveButton("Activate EFRP", null)
            .setNeutralButton(
                "📄 Export Recovery Sheet First",
                (d, w) -> showRecoverySheetGeneratorDialog())
            .setNegativeButton(android.R.string.cancel, null)
            .create();
    dlg.setOnShowListener(
        di ->
            dlg.getButton(AlertDialog.BUTTON_POSITIVE)
                .setOnClickListener(
                    v -> {
                      if (!ackBox.isChecked()) {
                        Toast.makeText(
                                activity,
                                "Please check the confirmation box (or export your Recovery Sheet first).",
                                Toast.LENGTH_LONG)
                            .show();
                        return;
                      }
                      dlg.dismiss();
                      commitSavePolicy();
                    }));
    dlg.show();
  }

  private void commitSavePolicy() {
    Activity activity = getActivity();
    if (activity == null) {
      return;
    }
    try {
      mDevicePolicyManager.setFactoryResetProtectionPolicy(
          mAdminComponentName,
          new FactoryResetProtectionPolicy.Builder()
              .setFactoryResetProtectionAccounts(mAccounts)
              .setFactoryResetProtectionEnabled(mEnabled)
              .build());
      loadPolicyFromSystem();
      renderDynamicSections();
      showToast(R.string.saved_factory_reset_protection_policy);
    } catch (Exception e) {
      Log.e(TAG, "Failed saving FRP policy", e);
      Toast.makeText(activity, "FRP not supported: " + e.getMessage(), Toast.LENGTH_LONG).show();
    }
  }

  private void showToast(@StringRes int stringResId) {
    Activity activity = getActivity();
    if (activity != null) {
      Toast.makeText(activity, stringResId, Toast.LENGTH_LONG).show();
    }
  }

  /**
   * Returns whether the given string is a valid Google account ID: exactly 21 ASCII decimal digits.
   */
  public static boolean isValidAccountId(String accountId) {
    if (accountId == null || accountId.length() != GOOGLE_ACCOUNT_ID_LENGTH) {
      return false;
    }
    for (int i = 0; i < accountId.length(); i++) {
      char c = accountId.charAt(i);
      if (c < '0' || c > '9') {
        return false;
      }
    }
    return true;
  }
}
