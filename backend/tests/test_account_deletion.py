from app.database import db
from tests.conftest import PASSWORD, headers_for, signup


def delete(client, email, password=PASSWORD):
    return client.post("/delete-account", json={"email": email, "password": password})


def test_deletion_erases_everything_but_anonymous_waits(client, email):
    body = signup(client, email, name="Dana Reed").json()
    h, user_id = headers_for(body["token"]), body["user"]["userId"]
    client.post("/checkin", headers=h, json={"userId": user_id, "placeId": "cafe_001"})
    client.post("/favorites/bank_001", headers=h)
    client.post("/reviews/bank_001", headers=h, json={"rating": 4, "comment": "Dana was here"})
    for _ in range(2):
        client.post("/reports", headers=h, json={"placeId": "hosp_001", "waitMinutes": 41})

    assert delete(client, email).status_code == 200

    # Search every table, so one added later can't be forgotten here.
    for table in db.rows("select tablename from pg_tables where schemaname = 'public'"):
        name = table["tablename"]
        left = db.rows(
            f"select * from {name} t where t::text like any(%s)",
            [f"%{user_id}%", f"%{email}%", "%Dana%"],
        )
        assert left == [], name
    kept = db.rows("select * from reports where place_id = 'hosp_001' and wait_minutes = 41")
    assert len({r["userId"] for r in kept}) == len(kept) >= 2
    db.run("delete from reports where wait_minutes = 41")


def test_deletion_needs_the_right_password(client, email):
    signup(client, email)
    assert delete(client, email, "wrong-password").status_code == 401
    assert client.post("/login", json={"email": email, "password": PASSWORD}).status_code == 200


def test_a_deleted_accounts_tokens_do_not_open_a_new_one_with_the_same_email(client, email):
    old = signup(client, email).json()
    delete(client, email)
    signup(client, email)

    assert client.get("/favorites", headers=headers_for(old["token"])).status_code == 401
    assert client.post("/refresh", json={"refreshToken": old["refreshToken"]}).status_code == 401
