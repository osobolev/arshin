package arshin.dto;

import java.util.List;

public record VerifyInfo(
    List<ItemVerify> verifyItems,
    boolean extraVerifyItems
) {

    public String getVerifyCount() {
        String size = String.valueOf(verifyItems.size());
        return extraVerifyItems ? size + "+" : size;
    }
}
