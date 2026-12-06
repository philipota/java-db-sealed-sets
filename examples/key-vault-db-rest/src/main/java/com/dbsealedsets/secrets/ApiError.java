package com.dbsealedsets.secrets;

public record ApiError(String error, String message, String requestId) {}