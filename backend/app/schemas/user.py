from typing import Annotated

from pydantic import BaseModel, Field

# Bounds keep oversized input a 422 instead of a 500 from passlib (4KB passwords).
Email = Annotated[str, Field(max_length=254)]
Password = Annotated[str, Field(max_length=1024)]
Username = Annotated[str, Field(max_length=100)]  # auth_service has the real rules


class SignupRequest(BaseModel):
    name: str = Field(max_length=100)
    email: Email
    password: Password
    username: Username | None = None  # a random one until they pick


class LoginRequest(BaseModel):
    email: Email  # or a username
    password: Password


class UserResponse(BaseModel):
    userId: str
    name: str  # only shown to them
    username: str  # what everyone else sees
    email: str
    createdAt: str
    mustConfirmEmail: bool  # before posting anything other people see
    hasPassword: bool  # False for people who have only used Google


class AuthResponse(BaseModel):
    message: str
    user: UserResponse
    token: str
    refreshToken: str


class RefreshRequest(BaseModel):
    refreshToken: str


class RefreshResponse(BaseModel):
    token: str
    refreshToken: str


class LogoutRequest(BaseModel):
    refreshToken: str | None = None


class ForgotPasswordRequest(BaseModel):
    email: Email  # or a username


class ForgotUsernameRequest(BaseModel):
    email: Email


class ResetPasswordRequest(BaseModel):
    token: str = Field(max_length=200)
    newPassword: Password


class VerifyEmailRequest(BaseModel):
    token: str = Field(max_length=200)


class GoogleAuthRequest(BaseModel):
    idToken: str = Field(max_length=8000)


class DeleteAccountRequest(BaseModel):
    """Proof it's really them: an email and password, or a fresh Google token."""

    email: Email = ""  # or a username
    password: Password = ""
    idToken: str | None = Field(None, max_length=8000)


class ChangeProfileRequest(BaseModel):
    """Only what is given changes."""

    name: str | None = Field(None, max_length=100)
    username: Username | None = None


class ChangeEmailRequest(BaseModel):
    newEmail: Email
    password: Password = ""
    idToken: str | None = Field(None, max_length=8000)  # instead, for Google-only accounts


class ChangePasswordRequest(BaseModel):
    currentPassword: Password
    newPassword: Password
