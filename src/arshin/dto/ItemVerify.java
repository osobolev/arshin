package arshin.dto;

public record ItemVerify(
    String organization,
    String typeName,
    String type,
    String modification,
    String factoryNum,
    String verifyDate,
    String validTo,
    String docNum,
    String acceptable,
    String link
) {}
