import Foundation

/// Arayüz dili. Varsayılan İngilizce; Türkçe Ayarlar'dan seçilir.
enum AppLanguage: String, CaseIterable, Identifiable {
    case english = "en"
    case turkish = "tr"

    var id: String { rawValue }
    /// Her dil kendi adıyla gösterilir
    var title: String { self == .english ? "English" : "Türkçe" }
    var locale: Locale { Locale(identifier: self == .english ? "en_US" : "tr_TR") }
}

enum Lang {
    /// Ayarlar'daki seçim (AppSettings günceller). Yalnızca ana iş parçacığında değişir.
    nonisolated(unsafe) static var current: AppLanguage = .english
}

/// Arayüz metni: önce İngilizce, sonra Türkçe karşılığı.
/// Metinler kodun yanında durur; böylece bir metni değiştiren iki dili birlikte görür.
@inline(__always)
func L(_ english: String, _ turkish: String) -> String {
    Lang.current == .turkish ? turkish : english
}
