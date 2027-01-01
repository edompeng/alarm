#pragma once

#include <cstdint>
#include <string>

namespace edom::alarm::core {

enum class OemVendorType { kSamsung, kIQOOVivo, kStandardAndroid };

class OemVendorAlarmHook {
   public:
    static OemVendorType DetectVendor(const std::string& manufacturer, const std::string& brand);
};

}  // namespace edom::alarm::core
