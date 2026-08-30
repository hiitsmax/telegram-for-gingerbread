package com.mx.gingergram.mtproto;

public interface Callback<T> {
    void onSuccess(T value);
    void onError(Throwable error);
}
