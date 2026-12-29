/*
 * Copyright (c) 2016. Eli Connelly
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 *    you may not use this file except in compliance with the License.
 *    You may obtain a copy of the License at
 *
 *      http://www.apache.org/licenses/LICENSE-2.0
 *
 *    Unless required by applicable law or agreed to in writing, software
 *    distributed under the License is distributed on an "AS IS" BASIS,
 *    WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 *    See the License for the specific language governing permissions and
 *    limitations under the License.
 */

package com.emogoth.android.phone.mimi.fragment;

import android.app.Activity;
import android.app.Dialog;
import android.content.Context;
import android.content.DialogInterface;
import android.content.Intent;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.text.Editable;
import android.text.Html;
import android.text.TextUtils;
import android.text.TextWatcher;
import android.util.Log;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import android.view.Window;
import android.view.WindowManager;
import android.view.inputmethod.InputMethodManager;
import android.webkit.MimeTypeMap;
import android.widget.AdapterView;
import android.widget.ArrayAdapter;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ViewSwitcher;

import androidx.activity.result.ActivityResultLauncher;
import androidx.activity.result.contract.ActivityResultContracts;
import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.appcompat.widget.AppCompatAutoCompleteTextView;
import androidx.appcompat.widget.AppCompatCheckBox;
import androidx.appcompat.widget.AppCompatEditText;
import androidx.appcompat.widget.AppCompatSpinner;
import androidx.appcompat.widget.AppCompatTextView;
import androidx.documentfile.provider.DocumentFile;
import androidx.lifecycle.ViewModelProvider;
import android.webkit.CookieManager;
import android.webkit.WebSettings;
import android.widget.Button;
import android.widget.EditText;
import android.widget.TextView;
import androidx.preference.PreferenceManager;
import com.emogoth.android.phone.mimi.fourchan.PostingProtocol;
import com.emogoth.android.phone.mimi.viewmodel.PostSubmissionViewModel;
import io.reactivex.Single;

import com.emogoth.android.phone.mimi.R;
import com.emogoth.android.phone.mimi.activity.MimiActivity;
import com.emogoth.android.phone.mimi.activity.SiteWindowActivity;
import com.emogoth.android.phone.mimi.adapter.PostOptionAdapter;
import com.emogoth.android.phone.mimi.app.MimiApplication;
import com.emogoth.android.phone.mimi.db.BoardTableConnection;
import com.emogoth.android.phone.mimi.db.DatabaseUtils;
import com.emogoth.android.phone.mimi.db.HistoryTableConnection;
import com.emogoth.android.phone.mimi.db.PostOptionTableConnection;
import com.emogoth.android.phone.mimi.db.UserPostTableConnection;
import com.emogoth.android.phone.mimi.dialog.CaptchaDialog;
import com.emogoth.android.phone.mimi.dialog.SiteCaptchaDialog;
import com.emogoth.android.phone.mimi.dialog.SitePostDialog;
import com.emogoth.android.phone.mimi.site.EarlierPostException;
import com.emogoth.android.phone.mimi.site.NotPostedException;
import com.emogoth.android.phone.mimi.site.PostCheck;
import com.emogoth.android.phone.mimi.site.PostLookalikeException;
import com.emogoth.android.phone.mimi.site.PostUncheckedException;
import com.emogoth.android.phone.mimi.site.AddedSite;
import com.emogoth.android.phone.mimi.site.BoardName;
import com.emogoth.android.phone.mimi.site.Site;
import com.emogoth.android.phone.mimi.site.SiteChecks;
import com.emogoth.android.phone.mimi.site.Sites;
import com.emogoth.android.phone.mimi.site.engine.BrowserCheckException;
import com.emogoth.android.phone.mimi.site.engine.CaptchaWantedException;
import com.emogoth.android.phone.mimi.site.engine.Captcha;
import com.emogoth.android.phone.mimi.site.engine.CaptchaAnswer;
import com.emogoth.android.phone.mimi.site.engine.Draft;
import com.emogoth.android.phone.mimi.site.engine.EngineType;
import com.emogoth.android.phone.mimi.site.engine.PostRefusedException;
import com.bumptech.glide.Glide;
import com.emogoth.android.phone.mimi.site.engine.SiteEngine;
import com.emogoth.android.phone.mimi.site.engine.SitePageNeededException;
import com.emogoth.android.phone.mimi.util.MimiPrefs;
import com.emogoth.android.phone.mimi.util.QuietPost;
import com.emogoth.android.phone.mimi.util.SiteForm;
import com.emogoth.android.phone.mimi.util.Extras;
import com.emogoth.android.phone.mimi.util.HttpClientFactory;
import com.emogoth.android.phone.mimi.util.KeyboardSpace;
import com.emogoth.android.phone.mimi.util.MimiUtil;
import com.emogoth.android.phone.mimi.util.ResourceUtils;
import com.emogoth.android.phone.mimi.util.RxUtil;
import com.emogoth.android.phone.mimi.view.IconTextView;
import com.google.android.material.bottomsheet.BottomSheetBehavior;
import com.google.android.material.bottomsheet.BottomSheetDialog;
import com.google.android.material.bottomsheet.BottomSheetDialogFragment;
import com.google.android.material.dialog.MaterialAlertDialogBuilder;
import com.mimireader.chanlib.ChanConnector;
import com.mimireader.chanlib.models.ChanPost;


import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

import io.reactivex.disposables.Disposable;


public class PostFragment extends BottomSheetDialogFragment {
    private static final String LOG_TAG = PostFragment.class.getSimpleName();

    private static final String EXTRA_NAME = "name";
    private static final String EXTRA_SUBJECT = "subject";
    private static final String EXTRA_EMAIL = "email";
    private static final String EXTRA_FILE = "file";
    private static final String EXTRA_MORE_FILES = "more_files";

    public static final int PICK_IMAGE = 2;
    private static final String CAPTCHA_DIALOG_TAG = "captcha_dialog";

    private long threadId;
    private int threadSize;
    private String boardName;
    private String boardTitle;

    private AppCompatEditText commentField;
    private AppCompatTextView nameText;

    private AppCompatAutoCompleteTextView nameInput;
    private AppCompatEditText optionsInput;
    private AppCompatEditText subjectInput;

    private ViewSwitcher replyFormViewSwitcher;
    private AppCompatTextView doneEditingButton;

    private String name = "";
    private String comment;
    private String email = "";
    private String subject = "";

    private PostingProtocol.Answer captchaAnswer;
    private PostSubmissionViewModel submission;
    private TextView postError;
    private Button openSitePage;
    // After a check on the site's page, sending is still up to the user.
    private final ActivityResultLauncher<Intent> siteCheck = registerForActivityResult(
            new ActivityResultContracts.StartActivityForResult(), result -> {
                if (result.getResultCode() != Activity.RESULT_OK || openSitePage == null) return;
                openSitePage.setVisibility(View.GONE);
                showPostError(getString(R.string.site_send_again));
            });
    // The form can also be sent from the site's own page, which says what became of it.
    private final ActivityResultLauncher<Intent> siteForm = registerForActivityResult(
            new ActivityResultContracts.StartActivityForResult(), result -> {
                final Intent page = result.getData();
                onSitePageClosed(page == null ? 0 : page.getLongExtra(SiteWindowActivity.EXTRA_THREAD, 0),
                        page == null ? 0 : page.getLongExtra(SiteWindowActivity.EXTRA_POST, 0),
                        page != null && page.getBooleanExtra(SiteWindowActivity.EXTRA_TRIED, false));
            });
    private Disposable siteQuestion;
    private ImageView attachedImage;
    private PostListener postListener;
    private boolean isNewPost = false;
    private boolean captchaRequired = true;
    private IconTextView clearImage;
    private ViewGroup attachedImageContainer;
    private AppCompatTextView attachImageButton;
    private AppCompatTextView sageButton;
    private boolean formCleared = false;

    private static final String EXTRA_NEWEST_KNOWN = "post_newest_known";
    /** Tells that the text is worth keeping even when the user closes the form without typing. */
    static final String EXTRA_TEXT_TOUCHED = "post_text_touched";
    private static final String FOUR_CHAN = "4chan.org";
    // Until the user changes it, the text is only what "Reply" put there.
    private boolean textTouched = false;
    private View sendButton;
    private View cancelButton;
    private AppCompatSpinner flagSelector;
    private AppCompatCheckBox spoilerSelection;

    private PostOptionAdapter adapter;

    private Disposable fetchPostOptionsSubscription;
    private Disposable addPostSubscription;

    private String selectedFlag = null;
    private String spoilerValue = null;

    private String imagePath;
    // Added sites can take several files in one post. These come after the first one.
    private final ArrayList<String> morePaths = new ArrayList<>();
    private LinearLayout moreFiles;
    private TextView addFileButton;
    private Uri imageUri;

    @Override
    public void onCreate(Bundle state) {
        super.onCreate(state);
        getChildFragmentManager().setFragmentResultListener(CaptchaDialog.RESULT, this, (key, result) -> {
            getChildFragmentManager().clearFragmentResult(CaptchaDialog.RESULT);
            if (submission == null || submission.isSending()) return;
            try {
                captchaAnswer = new PostingProtocol.Answer(boardName, isNewPost ? 0 : threadId,
                        result.getString("challenge"), result.getString("response"), result.getLong("expiresAt"));
                startPostCall();
            } catch (Exception error) { showPostError(getString(R.string.captcha_not_ready)); }
        });
        getChildFragmentManager().setFragmentResultListener(SitePostDialog.RESULT, this, (key, result) -> {
            getChildFragmentManager().clearFragmentResult(SitePostDialog.RESULT);
            if (result.getBoolean(SitePostDialog.RESULT_FULL_PAGE)) openFormPage();
            else onSitePageClosed(result.getLong(SitePostDialog.RESULT_THREAD), result.getLong(SitePostDialog.RESULT_POST),
                    result.getBoolean(SitePostDialog.RESULT_TRIED));
        });
        getChildFragmentManager().setFragmentResultListener(SiteCaptchaDialog.RESULT, this, (key, result) -> {
            getChildFragmentManager().clearFragmentResult(SiteCaptchaDialog.RESULT);
            if (result.getBoolean(SiteCaptchaDialog.RESULT_AGAIN)) {
                askSite(null);
            } else {
                final List<String> values = result.getStringArrayList(SiteCaptchaDialog.RESULT_VALUES);
                final String id = result.getString(SiteCaptchaDialog.RESULT_ID);
                sendToSite(new CaptchaAnswer(id == null ? "" : id, values == null ? new ArrayList<>() : values));
            }
        });
    }

    @Override
    public Dialog onCreateDialog(Bundle savedInstanceState) {
        return super.onCreateDialog(savedInstanceState);
    }

    @Override
    public View onCreateView(LayoutInflater inflater, @Nullable ViewGroup container, @Nullable Bundle savedInstanceState) {
        if (savedInstanceState != null) {
            if (!formCleared) {
                extractExtras(savedInstanceState);
            } else {
                formCleared = false;
            }
        } else {
            extractExtras(getArguments());
        }

        if (MimiUtil.getInstance().isLoggedIn()) {
            disableCaptcha();
        } else {
            enableCaptcha();
        }

        final View v = inflater.inflate(R.layout.reply_form_layout, container, false);
        sendButton = v.findViewById(R.id.submit_button);
        cancelButton = v.findViewById(R.id.cancel_button);
        flagSelector = v.findViewById(R.id.flag_selector);
        if ("pol".equals(boardName)) {
            flagSelector.setVisibility(View.VISIBLE);
            final Map<String, String> flagMap = ResourceUtils.getHashMapResource(getActivity(), R.xml.flags);
            final List<String> flagKeys = new ArrayList<>(flagMap.keySet());

            final String restoredFlag = selectedFlag;
            selectedFlag = "0";
            flagSelector.setOnItemSelectedListener(new AdapterView.OnItemSelectedListener() {
                @Override
                public void onItemSelected(AdapterView<?> adapterView, View view, int i, long l) {
                    String key = flagKeys.get(i);
                    selectedFlag = flagMap.get(key);
                }

                @Override
                public void onNothingSelected(AdapterView<?> adapterView) {
                    selectedFlag = "0";
                }
            });

            ArrayAdapter<String> flagAdapter = new ArrayAdapter<>(getActivity(), android.R.layout.simple_spinner_dropdown_item, flagKeys);
            flagSelector.setAdapter(flagAdapter);
            if (restoredFlag != null) for (int i = 0; i < flagKeys.size(); i++) {
                if (restoredFlag.equals(flagMap.get(flagKeys.get(i)))) { flagSelector.setSelection(i); break; }
            }
        }

        spoilerSelection = v.findViewById(R.id.spoiler_selection);
        if ("a".equals(boardName) || "lit".equals(boardName) || Sites.of(boardName).getHasSpoilers()) {
            spoilerSelection.setVisibility(View.VISIBLE);
            spoilerSelection.setOnCheckedChangeListener((compoundButton, checked) -> spoilerValue = checked ? "on" : null);
            spoilerSelection.setChecked("on".equals(spoilerValue));
        }

        return v;
    }

    @Override
    public void onViewCreated(@NonNull View view, @Nullable Bundle savedInstanceState) {
        super.onViewCreated(view, savedInstanceState);

        sendButton.setOnClickListener(v -> sendPost());

        cancelButton.setOnClickListener(v -> cancelPost());

        nameText = view.findViewById(R.id.edit_user_info);
        nameText.setOnClickListener(v -> replyFormViewSwitcher.setDisplayedChild(1));
        if (!TextUtils.isEmpty(name)) {
            nameText.setText(name);
        } else {
            nameText.setText("Anonymous");
        }

        nameInput = view.findViewById(R.id.name_input);
        if (!TextUtils.isEmpty(name)) {
            nameInput.setText(name);
        }
        nameInput.setThreshold(1);

        optionsInput = view.findViewById(R.id.options_input);

        if (!TextUtils.isEmpty(email)) {
            optionsInput.setText(email);
        }

        sageButton = view.findViewById(R.id.sage_info);
        sageButton.setOnClickListener(v -> {
            if (optionsInput != null) {
                optionsInput.setText("sage");
            }
        });

        subjectInput = view.findViewById(R.id.subject_input);
        if (!TextUtils.isEmpty(subject)) {
            subjectInput.setText(subject);
        }

        replyFormViewSwitcher = view.findViewById(R.id.reply_form_switcher);
        replyFormViewSwitcher.setInAnimation(getActivity(), R.anim.abc_fade_in);
        replyFormViewSwitcher.setOutAnimation(getActivity(), R.anim.abc_fade_out);
        replyFormViewSwitcher.setOnClickListener(v -> Log.i(LOG_TAG, "form clicked"));

        doneEditingButton = view.findViewById(R.id.done_info);
        doneEditingButton.setOnClickListener(v -> {
            if (!TextUtils.isEmpty(nameInput.getText().toString())) {
                nameText.setText(nameInput.getText().toString());
            } else {
                nameText.setText("Anonymous");
            }

            setEmail(optionsInput.getText().toString());
            setName(nameInput.getText().toString());
            setSubject(subjectInput.getText().toString());

            replyFormViewSwitcher.setDisplayedChild(0);
        });

        commentField = view.findViewById(R.id.comment_input);
        commentField.setOnFocusChangeListener((v, hasFocus) -> commentField.post(() -> {
            // A queued request must not reopen the composer's IME underneath
            // the child CAPTCHA window (especially during Android 10 insets).
            if (getActivity() != null && hasFocus && commentField.hasFocus()
                    && commentField.hasWindowFocus() && commentField.isAttachedToWindow()
                    && getChildFragmentManager().findFragmentByTag(CAPTCHA_DIALOG_TAG) == null) {
                InputMethodManager imm = (InputMethodManager) getActivity().getSystemService(Context.INPUT_METHOD_SERVICE);
                imm.showSoftInput(commentField, InputMethodManager.SHOW_IMPLICIT);
            }
        }));

        commentField.requestFocus();
        final Window window = getDialog() == null ? null : getDialog().getWindow();
        if (window != null) {
            window.setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE);
            // The sheet isn't there yet, and the space around it is what counts.
            view.post(() -> {
                final View area = getDialog() == null ? null : getDialog().findViewById(com.google.android.material.R.id.coordinator);
                if (area != null) view.getViewTreeObserver().addOnPreDrawListener(new KeyboardSpace(view, area, this::showCursor));
            });
        }

        if (!TextUtils.isEmpty(comment)) {
            commentField.setText(comment);
            commentField.setSelection(comment.length());
        }
        commentField.addTextChangedListener(new TextWatcher() {
            private String replaced = "";

            @Override
            public void beforeTextChanged(CharSequence text, int start, int count, int after) {
                replaced = text.subSequence(start, start + count).toString();
            }

            @Override
            public void onTextChanged(CharSequence text, int start, int before, int count) {
                // Keyboards sometimes put the same word back by themselves.
                if (!replaced.contentEquals(text.subSequence(start, start + count))) textTouched = true;
            }

            @Override
            public void afterTextChanged(Editable text) {}
        });

        attachedImage = view.findViewById(R.id.attached_image);

        clearImage = view.findViewById(R.id.clear_image);
        clearImage.setOnClickListener(v -> {
            if (!morePaths.isEmpty()) {
                deleteTemporaryAttachment(imagePath);
                imagePath = morePaths.remove(0);
                showAttachments();
                return;
            }
            cleanUpTempImage();
            clearAttachedImage();
        });

        attachedImageContainer = view.findViewById(R.id.image_container);
        attachedImageContainer.setVisibility(View.GONE);

        attachImageButton = view.findViewById(R.id.attach_image_button);
        attachImageButton.setOnClickListener(v -> pickImage());
        if (!TextUtils.isEmpty(imagePath) && new File(imagePath).isFile()) {
            if (!takesSeveralFiles()) attachedImage.setImageURI(Uri.fromFile(new File(imagePath)));
            attachedImageContainer.setVisibility(View.VISIBLE);
            attachImageButton.setVisibility(View.GONE);
        }
        moreFiles = view.findViewById(R.id.more_files);
        addFileButton = view.findViewById(R.id.add_file_button);
        addFileButton.setOnClickListener(v -> pickImage());
        if (takesSeveralFiles()) {
            attachImageButton.setText(R.string.attach_files);
            showAttachments();
        }
        postError = view.findViewById(R.id.post_error);
        openSitePage = view.findViewById(R.id.open_site_page);
        if (MimiPrefs.alwaysOfferSitePage(requireContext())) {
            final View openFormPage = view.findViewById(R.id.open_form_page);
            openFormPage.setVisibility(View.VISIBLE);
            openFormPage.setOnClickListener(v -> openFormPage());
        }
        submission = new ViewModelProvider(this).get(PostSubmissionViewModel.class);
        if (savedInstanceState != null && savedInstanceState.getBoolean("post_sending")
                && !submission.isSending() && submission.getState().getValue().receipt == null) {
            submission.interrupted(textToSend(), savedInstanceState.getLong(EXTRA_NEWEST_KNOWN));
            showPostError(getString(R.string.post_interrupted));
        }
        submission.open(boardName, isNewPost ? 0 : threadId, savedInstanceState == null ? 0 : savedInstanceState.getLong(EXTRA_NEWEST_KNOWN));
        submission.getState().observe(getViewLifecycleOwner(), state -> {
            setSending(state.sending);
            if (state.checking) showPostError(getString(R.string.post_looking));
            if (state.mayGo) {
                submission.consume();
                postError.setVisibility(View.GONE);
                view.post(this::send);
            } else if (state.receipt != null) {
                submission.consume();
                completePost(state.receipt);
            } else if (state.error != null) {
                submission.consume();
                captchaAnswer = null;
                if (state.error instanceof CaptchaWantedException) {
                    // Nothing was sent. Asked after this, because the form is still being updated here.
                    final String wanted = state.error.getLocalizedMessage();
                    showPostError(wanted);
                    if (postListener != null) postListener.onError(state.error);
                    view.post(() -> askSite(wanted));
                    return;
                }
                if (state.error instanceof SitePageNeededException) {
                    if (postListener != null) postListener.onError(state.error);
                    final boolean ownFormOnly = ((SitePageNeededException) state.error).getOwnFormOnly();
                    view.post(() -> {
                        if (!isAdded() || addedSite() == null) return;
                        if (ownFormOnly) showSitePanel(); else showSitePage();
                    });
                    return;
                }
                if (state.error instanceof PostLookalikeException) {
                    if (postListener != null) postListener.onError(state.error);
                    askAboutLookalike((PostLookalikeException) state.error);
                    return;
                }
                if (state.error instanceof EarlierPostException) {
                    if (postListener != null) postListener.onError(state.error);
                    askToSendAgain(((EarlierPostException) state.error).getReceipt());
                    return;
                }
                showPostError(getString(R.string.post_attempt_failed, state.error.getLocalizedMessage()));
                offerSitePage(state.error);
                if (state.error instanceof PostUncheckedException) askWhatToDo(); else explainFailure(state.error, true);
                if (postListener != null) postListener.onError(state.error);
            }
        });

    }

    private void pickImage() {
        Intent intent = new Intent();
        intent.setType("*/*");
        intent.setAction(Intent.ACTION_GET_CONTENT);

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.KITKAT) {
            String[] mimetypes = {"image/*", "video/*"};
            intent.putExtra(Intent.EXTRA_MIME_TYPES, mimetypes);
        }
        if (addedSite() != null) {
            // What else is allowed differs from board to board, and the site says so when it isn't.
            intent.putExtra(Intent.EXTRA_MIME_TYPES,
                    new String[]{"image/*", "video/*", "audio/*", "application/pdf"});
        }
        if (takesSeveralFiles()) intent.putExtra(Intent.EXTRA_ALLOW_MULTIPLE, true);

        if (getActivity() != null && getActivity() instanceof MimiActivity) {
            startActivityForResult(Intent.createChooser(intent, getString(R.string.select_picture)), PICK_IMAGE);
        }
    }

    @Override
    public void onRequestPermissionsResult(int requestCode, @NonNull String[] permissions, @NonNull int[] grantResults) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults);
    }

    /** Every added site but Futaba's lets one post have several files. */
    private boolean takesSeveralFiles() {
        final AddedSite site = addedSite();
        return site != null && site.getConfig().getEngine() != EngineType.FUTABA;
    }

    /** Shows the first file as before, with any others in a list under it. */
    private void showAttachments() {
        if (moreFiles == null || !isAdded()) return;
        final boolean attached = !TextUtils.isEmpty(imagePath) && new File(imagePath).isFile();
        if (attached) showPreview(attachedImage, imagePath);
        attachedImageContainer.setVisibility(attached ? View.VISIBLE : View.GONE);
        attachImageButton.setVisibility(attached ? View.GONE : View.VISIBLE);
        addFileButton.setVisibility(attached && takesSeveralFiles() ? View.VISIBLE : View.GONE);
        moreFiles.removeAllViews();
        for (String path : morePaths) {
            final View row = getLayoutInflater().inflate(R.layout.attached_file_row, moreFiles, false);
            final String fileName = new File(path).getName();
            showPreview(row.findViewById(R.id.file_preview), path);
            ((TextView) row.findViewById(R.id.file_title)).setText(fileName);
            final View remove = row.findViewById(R.id.file_remove);
            remove.setContentDescription(getString(R.string.remove_file, fileName));
            remove.setOnClickListener(v -> {
                deleteTemporaryAttachment(path);
                morePaths.remove(path);
                showAttachments();
            });
            moreFiles.addView(row);
        }
        moreFiles.setVisibility(morePaths.isEmpty() ? View.GONE : View.VISIBLE);
    }

    /** Glide reads only as much as fits the view, and takes a frame from a video. */
    private void showPreview(ImageView view, String path) {
        Glide.with(this).load(new File(path)).error(R.drawable.placeholder_image).into(view);
    }

    private void attachSeveral(Intent data) {
        final List<Uri> picked = new ArrayList<>();
        final android.content.ClipData clip = data.getClipData();
        for (int i = 0; clip != null && i < clip.getItemCount(); i++) picked.add(clip.getItemAt(i).getUri());
        if (picked.isEmpty() && data.getData() != null) picked.add(data.getData());
        boolean failed = false;
        for (Uri uri : picked) {
            final String before = imagePath;
            try {
                copyDocumentFileLocally(uri);
                if (!TextUtils.isEmpty(before) && !before.equals(imagePath)) {
                    morePaths.add(imagePath);
                    imagePath = before;
                }
            } catch (Exception e) {
                imagePath = before;
                failed = true;
            }
        }
        if (failed) showPostError(getString(R.string.post_attempt_failed, "Could not read attachment"));
        showAttachments();
    }

    private List<File> attachedFiles() {
        final List<File> files = new ArrayList<>();
        if (!TextUtils.isEmpty(imagePath)) files.add(new File(imagePath));
        for (String path : morePaths) files.add(new File(path));
        return files;
    }

    private void clearAttachedImage() {
        morePaths.clear();
        if (moreFiles != null) {
            moreFiles.removeAllViews();
            moreFiles.setVisibility(View.GONE);
            addFileButton.setVisibility(View.GONE);
        }
        imagePath = null;
        attachedImageContainer.setVisibility(View.GONE);
        attachImageButton.setVisibility(View.VISIBLE);
    }

    private void disableCaptcha() {
        captchaRequired = false;
    }

    private void enableCaptcha() {
        captchaRequired = true;
    }

    private PostSubmissionViewModel.Text textToSend() {
        return new PostSubmissionViewModel.Text(boardName, isNewPost ? 0 : threadId, orEmpty(subject), orEmpty(comment), attachedFiles());
    }

    /** Only the user can tell whether a short text that others could have written too is theirs. */
    private void askAboutLookalike(PostLookalikeException lookalike) {
        showPostError(getString(R.string.post_unsure));
        if (!isAdded() || getChildFragmentManager().isStateSaved()) return;
        final String text = Html.fromHtml(orEmpty(lookalike.getFound().getCom())).toString().trim();
        new MaterialAlertDialogBuilder(requireContext())
                .setTitle(R.string.post_yours_question)
                .setMessage(getString(R.string.post_yours_text, lookalike.getReceipt().post, text))
                .setPositiveButton(R.string.yes, (dialog, which) -> submission.finish(lookalike.getReceipt()))
                .setNegativeButton(R.string.no, (dialog, which) -> {
                    lookalike.getAttempt().getNotMine().add(lookalike.getReceipt().post);
                    showPostError(getString(R.string.site_page_closed));
                })
                .show();
    }

    /** The text was changed after a post that seemed to fail, and then turned out to have arrived. */
    private void askToSendAgain(PostingProtocol.Receipt earlier) {
        showPostError(getString(R.string.post_earlier_arrived, earlier.post));
        PostCheck.forget(boardName, isNewPost ? 0 : threadId);
        UserPostTableConnection.addPost(boardName, earlier.thread, earlier.post)
                .compose(DatabaseUtils.applySingleSchedulers())
                .subscribe(ignored -> {}, error -> Log.w(LOG_TAG, "Could not record posted ID locally"));
        if (!isAdded() || getChildFragmentManager().isStateSaved()) return;
        new MaterialAlertDialogBuilder(requireContext())
                .setTitle(R.string.post_send_again_question)
                .setMessage(getString(R.string.post_earlier_arrived, earlier.post))
                .setPositiveButton(R.string.post_send_too, (dialog, which) -> send())
                .setNegativeButton(R.string.not_now, null)
                .show();
    }

    /** Neither the site nor the thread could be asked, but the user may have seen what happened. */
    private void askWhatToDo() {
        if (!isAdded() || getChildFragmentManager().isStateSaved()) return;
        new MaterialAlertDialogBuilder(requireContext())
                .setTitle(R.string.site_posted_question)
                .setMessage(R.string.post_unchecked_text)
                .setPositiveButton(R.string.post_arrived, (dialog, which) -> finishWithoutNumber())
                .setNegativeButton(R.string.ok, null)
                .setNeutralButton(R.string.post_send_anyway, (dialog, which) -> {
                    PostCheck.forget(boardName, isNewPost ? 0 : threadId);
                    send();
                })
                .show();
    }

    private void completePost(PostingProtocol.Receipt receipt) {
        PostCheck.forget(boardName, isNewPost ? 0 : threadId);
        String postId = Long.toString(receipt.post);
        if (isNewPost) {
            threadId = receipt.thread;
            ChanPost firstPost = new ChanPost();
            firstPost.setName(TextUtils.isEmpty(name) ? "Anonymous" : name);
            firstPost.setCom(comment);
            firstPost.setComment(comment);
            firstPost.setSub(subject);
            firstPost.setSubject(subject);
            firstPost.setNo(receipt.post);
            if (MimiUtil.historyEnabled(MimiApplication.getInstance())) {
                HistoryTableConnection.putHistory(boardName, threadId, firstPost, 1)
                        .compose(DatabaseUtils.applySingleSchedulers())
                        .subscribe(ignored -> {}, error -> Log.w(LOG_TAG, "Could not save posted thread locally"));
            }
        }
        BoardTableConnection.incrementPostCount(boardName)
                .subscribe(ignored -> {}, error -> Log.w(LOG_TAG, "Could not update local post count"));
        if (!TextUtils.isEmpty(name)) PostOptionTableConnection.putPostOption(name)
                .compose(DatabaseUtils.applySingleSchedulers())
                .subscribe(ignored -> {}, error -> Log.w(LOG_TAG, "Could not store name suggestion"));
        savePost(postId);
        cleanUpTempImage();
        clearForm();
        if (postListener != null) postListener.onSuccess(postId);
        dismissAllowingStateLoss();
    }

    public void cleanUpTempImage() {
        deleteTemporaryAttachment(imagePath);
        for (String path : morePaths) deleteTemporaryAttachment(path);
    }

    private void deleteTemporaryAttachment(String path) {
        try {
            if (!TextUtils.isEmpty(path)) {
                File imageFile = new File(path);
                File uploadRoot = new File(requireContext().getCacheDir(), "upload");
                if (imageFile.getCanonicalPath().startsWith(uploadRoot.getCanonicalPath() + File.separator) && imageFile.exists()) {
                    imageFile.delete();
                }
            }
        } catch (Exception e) {
            Log.e(LOG_TAG, "Could not clean up posted image after submission", e);
        }
    }

    private void savePost(final String postId) {
        if (postId == null) {
            Exception e = new Exception("Post ID is null");
            Log.e(LOG_TAG, "Cannot convert null post ID to an integer", e);
            return;
        }
        final long id = Long.parseLong(postId);

        RxUtil.safeUnsubscribe(addPostSubscription);
        addPostSubscription = UserPostTableConnection.addPost(boardName, threadId, id)
                .compose(DatabaseUtils.applySingleSchedulers())
                .subscribe(success -> {
                    if (success) {
                        Log.d(LOG_TAG, "Added post to database: board=" + boardName + ", thread=" + threadId + ", post=" + postId);
                    } else {
                        Log.e(LOG_TAG, "Error Adding post to database: board=" + boardName + ", thread=" + threadId + ", post=" + postId);
                    }
                }, error -> Log.w(LOG_TAG, "Could not record posted ID locally"));
    }

    private String deletePassword() {
        android.content.SharedPreferences prefs = PreferenceManager.getDefaultSharedPreferences(requireContext());
        String password = prefs.getString("posting_delete_password", null);
        if (password == null) {
            password = java.util.UUID.randomUUID().toString();
            prefs.edit().putString("posting_delete_password", password).apply();
        }
        return password;
    }

    private void post() {
        Map<String, Object> params = new HashMap<>();
        if (!TextUtils.isEmpty(name)) params.put("name", name);
        if (!TextUtils.isEmpty(email)) params.put("email", email);
        if (!TextUtils.isEmpty(subject)) params.put("sub", subject);
        params.put("com", comment == null ? "" : comment);
        params.put("pwd", deletePassword());
        params.put("mode", "regist");
        if (selectedFlag != null) params.put("flag", selectedFlag);
        if (spoilerValue != null) params.put("spoiler", spoilerValue);
        if (!isNewPost) params.put("resto", Long.toString(threadId));
        if (captchaRequired) PostingProtocol.addCaptcha(params, captchaAnswer, boardName, isNewPost ? 0 : threadId, System.currentTimeMillis());
        captchaAnswer = null; // One explicit submission only; never reuse after an uncertain result.
        if (!TextUtils.isEmpty(imagePath)) params.put("upfile", new File(imagePath));
        PostingProtocol.board(boardName);
        ChanConnector connector = Sites.of(boardName).connector(createPostingClient());
        submission.submit(textToSend(), Single.defer(() -> connector.post(boardName, params)).map(PostingProtocol::parseResponse));
    }

    protected okhttp3.OkHttpClient createPostingClient() {
        return HttpClientFactory.getInstance().getPostingClient(WebSettings.getDefaultUserAgent(requireContext()),
                CookieManager.getInstance().getCookie(PostingProtocol.SYSTEM_ORIGIN),
                PostingProtocol.browserUrl(boardName, isNewPost ? 0 : threadId));
    }

    protected CaptchaDialog createCaptchaDialog(String board, long thread) {
        return CaptchaDialog.newInstance(board, thread);
    }

    /** The form just got smaller or larger, which can leave the line being typed out of sight. */
    private void showCursor() {
        final View typing = getView() == null ? null : getView().findFocus();
        if (typing instanceof EditText) ((EditText) typing).bringPointIntoView(((EditText) typing).getSelectionStart());
    }

    private void setSending(boolean sending) {
        setCancelable(!sending);
        if (getView() != null) setEnabledRecursively(getView(), !sending);
        // An icon looks the same when it can't be tapped, so this one is faded.
        if (sendButton != null) sendButton.setAlpha(sending ? 0.3f : 1f);
    }

    private void setEnabledRecursively(View view, boolean enabled) {
        view.setEnabled(enabled);
        if (view instanceof ViewGroup) for (int i = 0; i < ((ViewGroup) view).getChildCount(); i++) {
            setEnabledRecursively(((ViewGroup) view).getChildAt(i), enabled);
        }
    }

    private void showPostError(String message) {
        if (postError != null) { postError.setText(message); postError.setVisibility(View.VISIBLE); }
    }

    private void saveFormData() {
        if (commentField != null) comment = commentField.getText().toString();
        if (subjectInput != null) subject = subjectInput.getText().toString();
        if (optionsInput != null) email = optionsInput.getText().toString();
        if (nameInput != null) name = nameInput.getText().toString();
    }

    private void clearForm() {
        formCleared = true;
        nameInput.setText(null);
        commentField.setText(null);
        subjectInput.setText(null);
        optionsInput.setText(null);

        name = null;
        comment = null;
        subject = null;
        email = null;
        textTouched = false;

        clearAttachedImage();
    }

    @Override
    public void onResume() {
        super.onResume();

        // Material's bottom sheet needs a full-size host window. Shrinking the
        // window itself to wrap-content makes its insets/height feed back into
        // each other when a child CAPTCHA window takes focus on Android 10.
        // The sheet's own content still determines the visible form height.
        getDialog().getWindow().setLayout(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT);
        // In one piece above the keyboard, however long the text gets.
        final BottomSheetBehavior<?> sheet = ((BottomSheetDialog) getDialog()).getBehavior();
        sheet.setSkipCollapsed(true);
        sheet.setState(BottomSheetBehavior.STATE_EXPANDED);

        if (MimiUtil.getInstance().isLoggedIn()) {
            disableCaptcha();
        } else {
            enableCaptcha();
        }

        fetchPostOptionsSubscription = PostOptionTableConnection.fetchPostOptions()
                .compose(DatabaseUtils.applySingleSchedulers())
                .subscribe(postOptions -> {
                    if (getActivity() == null) {
                        return;
                    }

                    if (postOptions != null) {
                        adapter = new PostOptionAdapter(getActivity(), R.layout.post_option_item, postOptions);
                        nameInput.setAdapter(adapter);
                    }
                }, throwable -> Log.e(LOG_TAG, "Error fetching post options", throwable));

    }

    @Override
    public void onPause() {
        saveFormData();
        super.onPause();

        RxUtil.safeUnsubscribe(fetchPostOptionsSubscription);
    }

    @Override
    public void onDestroyView() {
        RxUtil.safeUnsubscribe(siteQuestion);
        super.onDestroyView();
    }

    @Override
    public void onSaveInstanceState(Bundle outState) {
        saveFormData();
        outState.putBoolean("post_sending", submission != null && submission.isSending());
        outState.putLong(EXTRA_NEWEST_KNOWN, submission == null ? 0 : submission.getKnown());
        outState.putString("post_flag", selectedFlag);
        outState.putString("post_spoiler", spoilerValue);
        outState.putLong(Extras.EXTRAS_THREAD_ID, threadId);
        outState.putString(Extras.EXTRAS_BOARD_NAME, boardName);
        outState.putString(Extras.EXTRAS_BOARD_TITLE, boardTitle);
        outState.putInt(Extras.EXTRAS_THREAD_SIZE, threadSize);

        outState.putString(Extras.EXTRAS_POST_COMMENT, comment);
        outState.putBoolean(EXTRA_TEXT_TOUCHED, textTouched);
        outState.putString(EXTRA_SUBJECT, subject);
        outState.putString(EXTRA_EMAIL, email);
        outState.putString(EXTRA_NAME, name);
        outState.putString(EXTRA_FILE, imagePath);
        outState.putStringArrayList(EXTRA_MORE_FILES, new ArrayList<>(morePaths));

        outState.putBoolean(Extras.EXTRAS_POST_NEW, isNewPost);

        super.onSaveInstanceState(outState);
    }

    /** The user has set nothing here, so there is nothing to keep for next time. */
    public boolean isUntouched() {
        return !textTouched && TextUtils.isEmpty(name) && TextUtils.isEmpty(email) && TextUtils.isEmpty(subject)
                && TextUtils.isEmpty(imagePath) && spoilerValue == null
                && (TextUtils.isEmpty(selectedFlag) || "0".equals(selectedFlag));
    }

    /** For the next time the form is opened. Text that only "Reply" put there isn't part of it. */
    public Bundle saveState() {
        saveFormData();

        Bundle state = new Bundle();
        state.putLong(Extras.EXTRAS_THREAD_ID, threadId);
        state.putString(Extras.EXTRAS_BOARD_NAME, boardName);
        state.putString(Extras.EXTRAS_BOARD_TITLE, boardTitle);
        state.putInt(Extras.EXTRAS_THREAD_SIZE, threadSize);

        state.putString(Extras.EXTRAS_POST_COMMENT, textTouched ? comment : "");
        state.putBoolean(EXTRA_TEXT_TOUCHED, textTouched);
        state.putString(EXTRA_SUBJECT, subject);
        state.putString(EXTRA_EMAIL, email);
        state.putString(EXTRA_NAME, name);
        state.putString(EXTRA_FILE, imagePath);
        state.putStringArrayList(EXTRA_MORE_FILES, new ArrayList<>(morePaths));

        state.putString("post_flag", selectedFlag);
        state.putString("post_spoiler", spoilerValue);
        state.putBoolean(Extras.EXTRAS_POST_NEW, isNewPost);

        return state;
    }

    private void extractExtras(final Bundle bundle) {
        if (bundle == null) return;
        if (bundle.containsKey(Extras.EXTRAS_THREAD_ID)) {
            threadId = bundle.getLong(Extras.EXTRAS_THREAD_ID);
        } else {
            isNewPost = true;
        }
        if (bundle.containsKey(Extras.EXTRAS_BOARD_NAME)) {
            boardName = bundle.getString(Extras.EXTRAS_BOARD_NAME);
        }

        boardTitle = bundle.getString(Extras.EXTRAS_BOARD_TITLE, null);
        threadSize = bundle.getInt(Extras.EXTRAS_THREAD_SIZE, 0);

        this.comment = bundle.getString(Extras.EXTRAS_POST_COMMENT, "");
        textTouched = bundle.getBoolean(EXTRA_TEXT_TOUCHED, !TextUtils.isEmpty(this.comment));

        if (bundle.containsKey(Extras.EXTRAS_POST_REPLY)) {
            String replyText = bundle.getString(Extras.EXTRAS_POST_REPLY);
            if (!TextUtils.isEmpty(replyText)) {
                if (!TextUtils.isEmpty(this.comment)) {
                    this.comment = this.comment + "\n\n";
                }
                this.comment = this.comment + replyText;
            }
        }

        subject = bundle.getString(EXTRA_SUBJECT, null);
        email = bundle.getString(EXTRA_EMAIL, null);
        name = bundle.getString(EXTRA_NAME, null);
        isNewPost = bundle.getBoolean(Extras.EXTRAS_POST_NEW, !bundle.containsKey(Extras.EXTRAS_THREAD_ID) || threadId <= 0);
        selectedFlag = bundle.getString("post_flag");
        spoilerValue = bundle.getString("post_spoiler");
        imagePath = bundle.getString(EXTRA_FILE, null);
        morePaths.clear();
        final List<String> saved = bundle.getStringArrayList(EXTRA_MORE_FILES);
        if (saved != null) morePaths.addAll(saved);
    }

    @Override
    public void onActivityResult(int requestCode, int resultCode, Intent data) {
        super.onActivityResult(requestCode, resultCode, data);
        if (requestCode == PICK_IMAGE && resultCode == android.app.Activity.RESULT_OK && data != null) {
            if (takesSeveralFiles()) {
                attachSeveral(data);
                return;
            }
            imageUri = data.getData();

            final String previousImage = imagePath;
            try {
                copyDocumentFileLocally(imageUri);
            } catch (Exception e) {
                imagePath = previousImage;
                showPostError(getString(R.string.post_attempt_failed, "Could not read attachment"));
                return;
            }
            if (previousImage != null && !previousImage.equals(imagePath)) deleteTemporaryAttachment(previousImage);

            if (attachedImage != null) {
                attachedImage.setImageURI(imageUri);
                attachedImageContainer.setVisibility(View.VISIBLE);
                attachImageButton.setVisibility(View.GONE);
            }
        }
    }

    private File copyDocumentFileLocally(Uri imageUri) throws Exception {
        File localFile = null;
        final Context context = getContext();
        if (context != null && imageUri != null) {
            final DocumentFile f = DocumentFile.fromSingleUri(context, imageUri);
            if (f == null) {
                throw new IOException("Could not open selected attachment");
            }

            String fileName = f.getName();
            if (fileName == null) {
                MimeTypeMap mtm = MimeTypeMap.getSingleton();
                fileName = "unknown." + mtm.getExtensionFromMimeType(f.getType());
            }
            fileName = new File(fileName).getName();
            File uploadDir = new File(context.getCacheDir(), "upload");
            if (!uploadDir.exists() && !uploadDir.mkdirs()) {
                throw new IOException("Could not create attachment cache directory");
            }

            if (fileName.isEmpty() || ".".equals(fileName) || "..".equals(fileName)) throw new IOException("Invalid attachment name");
            File selectionDir = new File(uploadDir, java.util.UUID.randomUUID().toString());
            if (!selectionDir.mkdir()) throw new IOException("Could not create attachment directory");
            localFile = new File(selectionDir, fileName);
            try (InputStream input = context.getContentResolver().openInputStream(f.getUri());
                 OutputStream output = new FileOutputStream(localFile, false)) {
                if (input == null) {
                    throw new IOException("Could not read selected attachment");
                }

                final byte[] buffer = new byte[4096];
                int count;
                while ((count = input.read(buffer)) != -1) {
                    output.write(buffer, 0, count);
                }
                output.flush();
            } catch (Exception error) {
                localFile.delete();
                selectionDir.delete();
                throw error;
            }

            imagePath = localFile.getAbsolutePath();
        }

        return localFile;
    }

    public String getName() {
        if (name == null && nameInput != null) {
            name = nameInput.getText().toString();
        }

        return name;
    }

    public void setName(String name) {
        this.name = name;
    }

    public String getComment() {
        if (TextUtils.isEmpty(comment) && commentField != null) {
            comment = commentField.getText().toString();
        }
        return comment;
    }

    public void setComment(String comment) {
        this.comment = comment;
    }

    public String getEmail() {
        if (email == null && optionsInput != null) {
            email = optionsInput.getText().toString();
        }

        return email;
    }

    public void setEmail(String email) {
        this.email = email;
    }

    public String getSubject() {
        return subject;
    }

    public void setSubject(String subject) {
        this.subject = subject;
    }

    public void setPostListener(final PostListener listener) {
        postListener = listener;
    }

    private void cancelPost() {
        cleanUpTempImage();
        clearForm();

        if (postListener != null) {
            postListener.onCanceled();
        } else if (getActivity() != null) {
            //getActivity().onBackPressed();
            dismiss();
        }
    }

    private void sendPost() {
        if (submission == null || submission.isSending()) return;
        saveFormData();
        if (TextUtils.isEmpty(comment) && TextUtils.isEmpty(imagePath)) {
            showPostError(getString(R.string.post_empty)); return;
        }
        // If it doesn't go through, the text has to be there again.
        textTouched = true;
        if (PostCheck.unclear(boardName, isNewPost ? 0 : threadId) != null) {
            // The last one may have arrived after all, and shouldn't be there twice.
            submission.recheck(textToSend());
        } else {
            send();
        }
    }

    private void send() {
        if (submission == null || submission.isSending() || !isAdded()) return;
        saveFormData();
        if (addedSite() != null) {
            askSite(null);
            return;
        }
        if (captchaRequired) {
            if (getChildFragmentManager().findFragmentByTag(CAPTCHA_DIALOG_TAG) != null) return;
            try {
                // The challenge owns the next input focus. Keep the draft, but
                // do not leave a pending keyboard request on the sheet below it.
                InputMethodManager input = (InputMethodManager) requireContext().getSystemService(Context.INPUT_METHOD_SERVICE);
                if (input != null) input.hideSoftInputFromWindow(commentField.getWindowToken(), 0);
                commentField.clearFocus();
                createCaptchaDialog(boardName, isNewPost ? 0 : threadId)
                        .show(getChildFragmentManager(), CAPTCHA_DIALOG_TAG);
            } catch (Exception error) { showPostError(getString(R.string.captcha_not_ready)); }
        } else startPostCall();
    }

    /** Null on 4chan, which keeps its own way of posting. */
    private AddedSite addedSite() {
        final Site site = Sites.of(boardName);
        return site instanceof AddedSite ? (AddedSite) site : null;
    }

    /**
     * Finds out what the site wants before a post, shows it, and then sends. The refusal is what the
     * site said to the last try, when that is why it is asked again.
     */
    private void askSite(@Nullable String refusal) {
        final AddedSite site = addedSite();
        if (site == null || submission == null || submission.isSending() || !isAdded()) return;
        InputMethodManager input = (InputMethodManager) requireContext().getSystemService(Context.INPUT_METHOD_SERVICE);
        if (input != null) input.hideSoftInputFromWindow(commentField.getWindowToken(), 0);
        openSitePage.setVisibility(View.GONE);
        showPostError(getString(R.string.site_preparing_post));
        setSending(true);
        final String board = BoardName.path(boardName);
        final long thread = isNewPost ? 0 : threadId;
        RxUtil.safeUnsubscribe(siteQuestion);
        final int fileCount = attachedFiles().size();
        siteQuestion = Single.fromCallable(() -> {
                    final SiteEngine engine = site.engine(HttpClientFactory.getInstance().getClient());
                    final Captcha captcha = engine.captcha(board, thread);
                    // Said now, so no captcha is solved for a post the board can't take.
                    final String problem = captcha instanceof Captcha.Page ? null : engine.fileProblem(board, thread, fileCount);
                    if (problem != null) throw new PostRefusedException(problem, null);
                    return captcha;
                })
                .compose(DatabaseUtils.applySingleSchedulers())
                .subscribe(captcha -> showSiteQuestion(captcha, refusal), error -> {
                    setSending(false);
                    showPostError(getString(R.string.post_attempt_failed, error.getLocalizedMessage()));
                    offerSitePage(error);
                    explainFailure(error, false);
                });
    }

    private void showSiteQuestion(Captcha captcha, @Nullable String refusal) {
        setSending(false);
        if (!isAdded()) return;
        if (getChildFragmentManager().isStateSaved()) {
            // The app went to the background in the meantime, where nothing can be shown.
            showPostError(getString(R.string.site_send_again));
            return;
        }
        postError.setVisibility(View.GONE);
        if (captcha instanceof Captcha.Page) {
            final AddedSite site = addedSite();
            if (site != null && (((Captcha.Page) captcha).getOwnFormOnly() || QuietPost.takesOwnFormOnly(site.getId()))) {
                showSitePanel();
            } else if (refusal == null && site != null && canSendQuietly(site)) {
                sendQuietly(site);
            } else {
                showSitePage();
            }
            return;
        }
        final SiteCaptchaDialog dialog = SiteCaptchaDialog.create(captcha, refusal);
        if (dialog == null && refusal != null) {
            // It would only refuse again.
            showPostError(getString(R.string.post_attempt_failed, refusal));
            offerSitePage(null);
        } else if (dialog == null) {
            sendToSite(null);
        } else {
            dialog.show(getChildFragmentManager(), CAPTCHA_DIALOG_TAG);
        }
    }

    /** The page of a vichan site may turn out to ask for nothing, so that is tried first, unless it already did ask. */
    private static boolean canSendQuietly(AddedSite site) {
        return site.getConfig().getEngine() == EngineType.VICHAN && !QuietPost.wasTurnedDown(site.getId());
    }

    /** Sends the site's own form without showing it. When the site does ask for something, the user gets to see it. */
    private void sendQuietly(AddedSite site) {
        if (submission == null || submission.isSending()) return;
        saveFormData();
        final List<File> files = attachedFiles();
        final String page = site.formUrl(boardName, isNewPost ? 0 : threadId);
        final SiteForm form = new SiteForm(draft(files), site.getId());
        showPostError(getString(R.string.site_sending_page));
        final ViewGroup screen = requireActivity().findViewById(android.R.id.content);
        submission.submit(textToSend(), Single.fromCallable(() -> new QuietPost(form, page, screen).send()));
        if (postListener != null) postListener.onStartPost();
    }

    /** The site's own form in a small window. The user's tap on its button is what the site wants to see. */
    private void showSitePanel() {
        final AddedSite site = addedSite();
        if (site == null || !isAdded() || getChildFragmentManager().findFragmentByTag(CAPTCHA_DIALOG_TAG) != null) return;
        if (getChildFragmentManager().isStateSaved()) {
            showPostError(getString(R.string.site_send_again));
            return;
        }
        saveFormData();
        postError.setVisibility(View.GONE);
        SitePostDialog.create(site.getId(), site.formUrl(boardName, isNewPost ? 0 : threadId), draft(attachedFiles()))
                .show(getChildFragmentManager(), CAPTCHA_DIALOG_TAG);
    }

    /** Back from the site's own form. Without a number the site may still have taken the post, if it was sent. */
    private void onSitePageClosed(long thread, long post, boolean tried) {
        if (submission == null || openSitePage == null || !isAdded()) return;
        if (post > 0) {
            openSitePage.setVisibility(View.GONE);
            submission.finish(new PostingProtocol.Receipt(isNewPost ? (thread > 0 ? thread : post) : threadId, post));
            return;
        }
        if (tried) submission.lookFor(textToSend()); else showPostError(getString(R.string.site_page_closed));
    }

    /** The user saw the post go through, but its number isn't known. */
    private void finishWithoutNumber() {
        if (!isAdded()) return;
        PostCheck.forget(boardName, isNewPost ? 0 : threadId);
        cleanUpTempImage();
        clearForm();
        if (postListener != null) postListener.onSuccess("");
        dismissAllowingStateLoss();
    }

    private void showSitePage() {
        showPostError(getString(R.string.site_page_needed));
        offerSitePage(null);
        openSitePage.performClick();
    }

    private void sendToSite(@Nullable CaptchaAnswer answer) {
        final AddedSite site = addedSite();
        if (site == null || !isAdded() || submission == null || submission.isSending()) return;
        saveFormData();
        postError.setVisibility(View.GONE);
        final List<File> files = attachedFiles();
        for (File file : files) {
            if (!file.isFile()) {
                showPostError(getString(R.string.post_attempt_failed, "Attachment is no longer available"));
                return;
            }
        }
        final Draft draft = draft(files);
        showPostError(getString(R.string.site_sending_post));
        submission.submit(textToSend(), Single.fromCallable(() -> site.engine(HttpClientFactory.getInstance().getClient()).post(draft, answer)));
        if (postListener != null) postListener.onStartPost();
    }

    private Draft draft(List<File> files) {
        return new Draft(BoardName.path(boardName), isNewPost ? 0 : threadId, orEmpty(name), orEmpty(email),
                orEmpty(subject), orEmpty(comment), deletePassword(), files, spoilerValue != null, orEmpty(selectedFlag));
    }

    private static String orEmpty(String text) {
        return text == null ? "" : text;
    }

    /** After a refusal, the site's own page is always one tap away, with everything filled in. */
    private void offerSitePage(@Nullable Throwable error) {
        final AddedSite site = addedSite();
        if (site == null || openSitePage == null) return;
        final BrowserCheckException check = SiteChecks.find(error);
        final String refusedPage = error instanceof PostRefusedException ? ((PostRefusedException) error).getPage() : null;
        final String page = check != null ? check.getUrl()
                : refusedPage != null ? refusedPage : site.formUrl(boardName, isNewPost ? 0 : threadId);
        openSitePage.setText(check != null || refusedPage != null ? R.string.site_check_open : R.string.site_open_page);
        // One button for the form is enough.
        final boolean isForm = check == null && refusedPage == null;
        openSitePage.setVisibility(isForm && MimiPrefs.alwaysOfferSitePage(requireContext()) ? View.GONE : View.VISIBLE);
        openSitePage.setOnClickListener(view -> openSitePage(site, page, check != null, check != null || refusedPage != null));
    }

    /** Opens the site in the app, either for a check or, with everything filled in, to post there. */
    private void openSitePage(AddedSite site, String page, boolean closesItself, boolean isCheck) {
        saveFormData();
        if (isCheck) {
            siteCheck.launch(SiteWindowActivity.intent(requireContext(), site.getId(), page, closesItself));
            return;
        }
        openForm(site.getId(), page);
    }

    /** The thread or board on the site itself, with everything filled in so far. */
    private void openFormPage() {
        if (submission == null || submission.isSending() || !isAdded()) return;
        final AddedSite site = addedSite();
        final long thread = isNewPost ? 0 : threadId;
        if (site != null) openForm(site.getId(), site.formUrl(boardName, thread));
        else openForm(FOUR_CHAN, PostingProtocol.browserUrl(BoardName.path(boardName), thread));
    }

    private void openForm(String siteId, String page) {
        saveFormData();
        // Whatever happens on the page, the text has to be there afterwards.
        if (!TextUtils.isEmpty(comment)) textTouched = true;
        if (!TextUtils.isEmpty(comment)) {
            final android.content.ClipboardManager clipboard = (android.content.ClipboardManager)
                    requireContext().getSystemService(Context.CLIPBOARD_SERVICE);
            if (clipboard != null) clipboard.setPrimaryClip(android.content.ClipData.newPlainText("post", comment));
        }
        siteForm.launch(SiteWindowActivity.formIntent(requireContext(), siteId, page, draft(attachedFiles())));
    }

    /** The line in the form is easy to miss, so what an added site says is also shown on its own. */
    private void explainFailure(Throwable error, boolean sent) {
        if (addedSite() == null || !isAdded() || getChildFragmentManager().isStateSaved()) return;
        final boolean check = SiteChecks.find(error) != null;
        final boolean refused = !sent || check || error instanceof PostRefusedException || error instanceof NotPostedException;
        final MaterialAlertDialogBuilder dialog = new MaterialAlertDialogBuilder(requireContext())
                .setTitle(refused ? R.string.site_post_failed : R.string.site_post_unsure)
                .setMessage(error.getLocalizedMessage())
                .setNegativeButton(R.string.ok, null);
        if (check || error instanceof PostRefusedException && ((PostRefusedException) error).getPage() != null) {
            dialog.setPositiveButton(R.string.site_check_open, (d, which) -> openSitePage.performClick());
        }
        dialog.show();
    }

    private void startPostCall() {
        if (!isAdded() || submission == null || submission.isSending()) return;
        try {
            saveFormData();
            if (postError != null) postError.setVisibility(View.GONE);
            post();
            if (postListener != null) postListener.onStartPost();
        } catch (Exception error) {
            captchaAnswer = null;
            showPostError(getString(R.string.post_attempt_failed, error.getLocalizedMessage()));
        }
    }

    @Override
    public void onDismiss(DialogInterface dialog) {
        if (postListener != null) {
            postListener.onDismiss();
        }
        super.onDismiss(dialog);
    }

    public interface PostListener {
        void onDismiss();

        void onCanceled();

        void onStartPost();

        void onSuccess(final String postId);

        void onError(final Throwable error);
    }
}
