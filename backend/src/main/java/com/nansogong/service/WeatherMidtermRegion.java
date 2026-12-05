package com.nansogong.service;

/** 기상청 중기육상예보 구역. 구역을 확정할 수 없는 주소·별도 도서 구역은 임의로 대입하지 않는다. */
final class WeatherMidtermRegion {
    record Region(String id, String name) {}

    private WeatherMidtermRegion() {}

    static Region of(String address) {
        if (address == null || address.isBlank()) return null;
        String[] parts = address.strip().split("\\s+");
        String province = parts[0];
        if (address.contains("울릉") || address.contains("독도") || address.contains("옹진군")) return null;
        if (province.startsWith("서울") || province.startsWith("인천") || province.startsWith("경기")) return new Region("11B00000", "서울·인천·경기");
        if (province.startsWith("강원") && parts.length > 1) {
            String city = parts[1];
            if (city.matches("(강릉|동해|태백|속초|삼척|고성|양양)(시|군)")) return new Region("11D20000", "강원 영동");
            if (city.matches("(춘천|원주|홍천|횡성|영월|평창|정선|철원|화천|양구|인제)(시|군)")) return new Region("11D10000", "강원 영서");
            return null;
        }
        if (province.startsWith("충북") || province.startsWith("충청북")) return new Region("11C10000", "충청북도");
        if (province.startsWith("대전") || province.startsWith("세종") || province.startsWith("충남") || province.startsWith("충청남")) return new Region("11C20000", "대전·세종·충남");
        if (province.startsWith("전북") || province.startsWith("전라북")) return new Region("11F10000", "전북");
        if (province.startsWith("광주") || province.startsWith("전남") || province.startsWith("전라남")) return new Region("11F20000", "광주·전남");
        if (province.startsWith("대구") || province.startsWith("경북") || province.startsWith("경상북")) return new Region("11H10000", "대구·경북");
        if (province.startsWith("부산") || province.startsWith("울산") || province.startsWith("경남") || province.startsWith("경상남")) return new Region("11H20000", "부산·울산·경남");
        if (province.startsWith("제주")) return new Region("11G00000", "제주");
        return null;
    }
}
