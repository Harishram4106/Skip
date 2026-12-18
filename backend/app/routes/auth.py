from fastapi import APIRouter, BackgroundTasks, Depends, Header

from app.schemas.user import (
    AuthResponse,
    ChangeEmailRequest,
    ChangePasswordRequest,
    ChangeProfileRequest,
    DeleteAccountRequest,
    ForgotPasswordRequest,
    ForgotUsernameRequest,
    GoogleAuthRequest,
    LoginRequest,
    LogoutRequest,
    RefreshRequest,
    RefreshResponse,
    ResetPasswordRequest,
    SignupRequest,
    UserResponse,
    VerifyEmailRequest,
)
from app.database import db
from app.services import auth_service, email_links, oauth_service, photo_service
from app.utils.deps import decode_bearer, get_current_user
from app.utils.rate_limit import rate_limit

router = APIRouter(tags=["auth"])


@router.post("/signup", response_model=AuthResponse, dependencies=[Depends(rate_limit)])
def signup(req: SignupRequest, background: BackgroundTasks):
    created = auth_service.signup(req)
    background.add_task(email_links.send_verification, created.user.email)
    return created


@router.post("/login", response_model=AuthResponse, dependencies=[Depends(rate_limit)])
def login(req: LoginRequest):
    return auth_service.login(req)


# Not rate limited: refresh tokens are signed, so they can't be guessed, and a
# per-IP limit would sign out everyone sharing a network.
@router.post("/refresh", response_model=RefreshResponse)
def refresh(req: RefreshRequest):
    return auth_service.refresh(req)


@router.post("/logout")
def logout(req: LogoutRequest | None = None, authorization: str | None = Header(None)):
    auth_service.logout(decode_bearer(authorization), req.refreshToken if req else None)
    return {"message": "Logged out"}


# ─── Password reset ───────────────────────────────────────────────────────────

@router.post("/forgot-password", dependencies=[Depends(rate_limit)])
def forgot_password(req: ForgotPasswordRequest, background: BackgroundTasks):
    email_links.require_email()
    background.add_task(email_links.send_reset_link, req)
    return {"message": email_links.RESET_REQUESTED}


@router.post("/forgot-username", dependencies=[Depends(rate_limit)])
def forgot_username(req: ForgotUsernameRequest, background: BackgroundTasks):
    email_links.require_email()
    background.add_task(email_links.send_username, req)
    return {"message": email_links.USERNAME_REQUESTED}


@router.post("/reset-password", dependencies=[Depends(rate_limit)])
def reset_password(req: ResetPasswordRequest):
    return {"message": email_links.reset_password(req)}


# ─── The signed-in user, and confirming their address ─────────────────────────

@router.get("/me", response_model=UserResponse)
def me(current_user: dict = Depends(get_current_user)):
    return auth_service.to_response(db.get_user_by_id(current_user["user_id"]))


@router.patch("/me", response_model=UserResponse)
def change_profile(req: ChangeProfileRequest, current_user: dict = Depends(get_current_user)):
    return auth_service.change_profile(current_user["user_id"], req)


@router.post("/me/email", dependencies=[Depends(rate_limit)])
def change_email(
    req: ChangeEmailRequest, background: BackgroundTasks, current_user: dict = Depends(get_current_user)
):
    email_links.require_email()
    user, new_email = auth_service.check_email_change(current_user["user_id"], req)
    background.add_task(email_links.start_email_change, user, new_email)
    return {"message": f"Open the link we sent to {new_email} to finish changing your email."}


@router.post("/me/password", response_model=AuthResponse, dependencies=[Depends(rate_limit)])
def change_password(req: ChangePasswordRequest, current_user: dict = Depends(get_current_user)):
    return auth_service.change_password(current_user["user_id"], req)


@router.post("/verify-email", dependencies=[Depends(rate_limit)])
def verify_email(req: VerifyEmailRequest):
    return {"message": email_links.verify_email(req)}


@router.post("/resend-verification", dependencies=[Depends(rate_limit)])
def resend_verification(background: BackgroundTasks, current_user: dict = Depends(get_current_user)):
    email_links.require_email()
    # From the database: the address in the token is out of date after a change.
    user = db.get_user_by_id(current_user["user_id"])
    background.add_task(email_links.send_verification, user["email"])
    return {"message": "Check your inbox for a link, and your spam folder too."}


# ─── Account deletion ─────────────────────────────────────────────────────────

# Takes the password instead of a token so the web page can use it too: Google Play
# requires a way to delete an account without the app.
@router.post("/delete-account", dependencies=[Depends(rate_limit)])
def delete_account(req: DeleteAccountRequest, background: BackgroundTasks):
    auth_service.delete_account(req)
    background.add_task(photo_service.empty_trash)
    return {"message": "Your account and its data have been deleted."}


# ─── Google Sign-In ───────────────────────────────────────────────────────────

@router.post("/auth/google", response_model=AuthResponse, dependencies=[Depends(rate_limit)])
def google_sign_in(req: GoogleAuthRequest):
    return oauth_service.sign_in_with_google(req.idToken)
