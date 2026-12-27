#include "NexusInbox.h"
#include "NexusPolicy.h"

#include "Containers/StringConv.h"
#include "HAL/PlatformMisc.h"
#include "Misc/Paths.h"
#include "Policies/CondensedJsonPrintPolicy.h"
#include "Serialization/JsonReader.h"
#include "Serialization/JsonSerializer.h"
#include "Serialization/JsonWriter.h"
#include "Windows/WindowsHWrapper.h"
#include "Windows/AllowWindowsPlatformTypes.h"
#include <bcrypt.h>

namespace NexusLink::Inbox
{
static std::basic_string_view<TCHAR> View(const FString& Value)
{
    return {*Value, static_cast<std::size_t>(Value.Len())};
}

bool IsJobId(const FString& Id)
{
    return Policy::JobId(View(Id));
}

bool Validate(const FJsonObject& Plan, const FString& Id, const FString& Session)
{
    auto String = [&Plan](const TCHAR* Key)
    {
        FString Value;
        if (Plan.HasTypedField<EJson::String>(Key)) Plan.TryGetStringField(Key, Value);
        return Value;
    };
    auto Integer = [&Plan](const TCHAR* Key, int32 Low, int32 High)
    {
        double Number = 0;
        return Plan.HasTypedField<EJson::Number>(Key) && Plan.TryGetNumberField(Key, Number) &&
            Policy::Integer(Number, Low, High);
    };
    const FString Name = String(TEXT("name"));
    if (!Policy::AssetName(View(Name))) return false;
    const FString Target = String(TEXT("target"));
    const FString Collision = String(TEXT("collision"));
    const FString Placement = String(TEXT("placement"));
    const FString Shot = String(TEXT("shot"));
    return Plan.Values.Num() == 14 && IsJobId(Id) && String(TEXT("id")).Equals(Id, ESearchCase::CaseSensitive) &&
        Policy::IsLowerHex(View(Session), 32) && String(TEXT("session")).Equals(Session, ESearchCase::CaseSensitive) &&
        Policy::IsLowerHex(View(String(TEXT("sha256"))), 64) && Integer(TEXT("bytes"), 32, MaxBytes) &&
        Integer(TEXT("heightCm"), 1, 10000) && Integer(TEXT("yaw"), -180, 180) &&
        Integer(TEXT("roughness"), -1, 100) && Integer(TEXT("slot"), -1, 255) &&
        Plan.HasTypedField<EJson::Boolean>(TEXT("capture")) &&
        (Placement != TEXT("none") || (Shot == TEXT("none") && Plan.GetIntegerField(TEXT("yaw")) == 0)) &&
        (Plan.GetIntegerField(TEXT("roughness")) != -1 || Plan.GetIntegerField(TEXT("slot")) == -1) &&
        Target.Equals(Target.ToLower(), ESearchCase::CaseSensitive) &&
        Collision.Equals(Collision.ToLower(), ESearchCase::CaseSensitive) &&
        Placement.Equals(Placement.ToLower(), ESearchCase::CaseSensitive) &&
        Shot.Equals(Shot.ToLower(), ESearchCase::CaseSensitive) &&
        (Target == TEXT("desktop") || Target == TEXT("vr") || Target == TEXT("mobile")) &&
        (Collision == TEXT("hulls") || Collision == TEXT("box") || Collision == TEXT("none")) &&
        (Placement == TEXT("none") || Placement == TEXT("origin") || Placement == TEXT("surface") || Placement == TEXT("replace")) &&
        (Shot == TEXT("none") || Shot == TEXT("turntable") || Shot == TEXT("dolly"));
}

FString Encode(const TSharedRef<FJsonObject>& Object)
{
    FString Json;
    const auto Writer = TJsonWriterFactory<TCHAR, TCondensedJsonPrintPolicy<TCHAR>>::Create(&Json);
    FJsonSerializer::Serialize(Object, Writer);
    return Json;
}

// Local, existing directories only. Never resolve any path or leaf name from the request.
static bool Directory(const FString& Id, FString& Path)
{
    if (!IsJobId(Id)) return false;
    Path = FPlatformMisc::GetEnvironmentVariable(TEXT("LOCALAPPDATA"));
    if (Path.Len() < 3 || Path[1] != ':' || FPaths::IsRelative(Path)) return false;
    const DWORD RootAttr = ::GetFileAttributesW(*Path);
    if (RootAttr == INVALID_FILE_ATTRIBUTES || !(RootAttr & FILE_ATTRIBUTE_DIRECTORY) || (RootAttr & FILE_ATTRIBUTE_REPARSE_POINT)) return false;
    for (const FString& Part : { FString(TEXT("NexusLink")), FString(TEXT("Jobs")), Id })
    {
        Path = FPaths::Combine(Path, Part);
        FPaths::MakePlatformFilename(Path);
        const DWORD Attr = ::GetFileAttributesW(*Path);
        if (Attr == INVALID_FILE_ATTRIBUTES || !(Attr & FILE_ATTRIBUTE_DIRECTORY) || (Attr & FILE_ATTRIBUTE_REPARSE_POINT)) return false;
    }
    return true;
}

static bool Missing(const FString& Path)
{
    return ::GetFileAttributesW(*Path) == INVALID_FILE_ATTRIBUTES && ::GetLastError() == ERROR_FILE_NOT_FOUND;
}

static bool Read(const FString& Path, int32 Limit, TArray<uint8>& Data)
{
    HANDLE File = ::CreateFileW(*Path, GENERIC_READ, FILE_SHARE_READ, nullptr, OPEN_EXISTING,
        FILE_FLAG_OPEN_REPARSE_POINT | FILE_FLAG_SEQUENTIAL_SCAN, nullptr);
    if (File == INVALID_HANDLE_VALUE) return false;
    BY_HANDLE_FILE_INFORMATION Info{};
    bool bOk = ::GetFileInformationByHandle(File, &Info) && Info.nNumberOfLinks == 1 &&
        !(Info.dwFileAttributes & (FILE_ATTRIBUTE_REPARSE_POINT | FILE_ATTRIBUTE_DIRECTORY)) &&
        Info.nFileSizeHigh == 0 && Info.nFileSizeLow > 0 && Info.nFileSizeLow <= static_cast<DWORD>(Limit);
    if (bOk)
    {
        DWORD Count = 0;
        Data.SetNumUninitialized(static_cast<int32>(Info.nFileSizeLow));
        bOk = ::ReadFile(File, Data.GetData(), Info.nFileSizeLow, &Count, nullptr) && Count == Info.nFileSizeLow;
    }
    ::CloseHandle(File);
    return bOk;
}

static bool WriteNew(const FString& Path, const void* Data, DWORD Length)
{
    HANDLE File = ::CreateFileW(*Path, GENERIC_WRITE, 0, nullptr, CREATE_NEW, FILE_ATTRIBUTE_NORMAL, nullptr);
    if (File == INVALID_HANDLE_VALUE) return false;
    DWORD Count = 0;
    const bool bOk = ::WriteFile(File, Data, Length, &Count, nullptr) && Count == Length && ::FlushFileBuffers(File);
    ::CloseHandle(File);
    if (!bOk) ::DeleteFileW(*Path);
    return bOk;
}

TSharedPtr<FJsonObject> ReadRequest(const FString& Id, const FString& Session, TArray<uint8>& Original)
{
    FString Path;
    TArray<uint8> Bytes;
    if (!Directory(Id, Path) || !Missing(Path / TEXT("approved.flag")) || !Missing(Path / TEXT("result.json")) ||
        !Missing(Path / TEXT("before.png")) || !Missing(Path / TEXT("after.png")) ||
        !Read(Path / TEXT("request.json"), 4096, Bytes)) return nullptr;
    const FUTF8ToTCHAR Decoded(reinterpret_cast<const ANSICHAR*>(Bytes.GetData()), Bytes.Num());
    TSharedPtr<FJsonObject> Plan;
    const auto Reader = TJsonReaderFactory<>::Create(FString(Decoded.Length(), Decoded.Get()));
    if (!FJsonSerializer::Deserialize(Reader, Plan) || !Plan.IsValid() || !Validate(*Plan, Id, Session)) return nullptr;
    Original = MoveTemp(Bytes);
    return Plan;
}

FString Digest(TArray<uint8>& Bytes)
{
    uint8 Hash[32] = {};
    BCRYPT_ALG_HANDLE Algorithm = nullptr;
    if (::BCryptOpenAlgorithmProvider(&Algorithm, BCRYPT_SHA256_ALGORITHM, nullptr, 0) < 0) return {};
    const auto Status = ::BCryptHash(Algorithm, nullptr, 0, Bytes.GetData(), Bytes.Num(), Hash, sizeof(Hash));
    ::BCryptCloseAlgorithmProvider(Algorithm, 0);
    return Status < 0 ? FString() : BytesToHex(Hash, sizeof(Hash)).ToLower();
}

FPayload ReadSource(const FString& Id, const FString& ExpectedDigest, int32 ExpectedSize)
{
    FPayload Payload;
    FString Path;
    if (!Directory(Id, Path) || ExpectedSize < 32 || ExpectedSize > MaxBytes ||
        !Read(Path / TEXT("source.glb"), ExpectedSize, Payload.Bytes) ||
        Payload.Bytes.Num() != ExpectedSize || !Digest(Payload.Bytes).Equals(ExpectedDigest, ESearchCase::CaseSensitive))
    {
        Payload.Error = TEXT("The staged source did not match the approved size or SHA-256 digest. Send a new revision.");
    }
    else
    {
        Payload.Error = CheckGlb(Payload.Bytes, Payload.Review);
    }
    return Payload;
}

static bool RegularFile(const FString& Path)
{
    const DWORD Attr = ::GetFileAttributesW(*Path);
    return Attr != INVALID_FILE_ATTRIBUTES && !(Attr & (FILE_ATTRIBUTE_DIRECTORY | FILE_ATTRIBUTE_REPARSE_POINT));
}

bool Cancelled(const FString& Id)
{
    FString Path;
    // Cleanup can remove the staged inputs before the job directory itself.
    return !Directory(Id, Path) || !Missing(Path / TEXT("cancel.flag")) ||
        !RegularFile(Path / TEXT("request.json")) || !RegularFile(Path / TEXT("source.glb"));
}

bool Approved(const FString& Id)
{
    FString Path;
    return !Cancelled(Id) && Directory(Id, Path) && RegularFile(Path / TEXT("approved.flag"));
}

bool Claim(const FString& Id, const TArray<uint8>& Original)
{
    FString Path;
    TArray<uint8> Current;
    // Bind approval to exactly the plan reviewed in Slate. Never re-parse a changed
    // request or replace the source snapshot verified by the worker.
    return Directory(Id, Path) && Read(Path / TEXT("request.json"), 4096, Current) &&
        Current == Original && !Cancelled(Id) && WriteNew(Path / TEXT("approved.flag"), "1", 1) &&
        Approved(Id);
}

static bool PublishAtomic(const FString& Id, const TCHAR* Leaf, const void* Data, DWORD Size, bool bReplace)
{
    FString Path;
    if (!Directory(Id, Path)) return false;
    const FString Temp = Path / (FString(Leaf) + TEXT(".tmp"));
    const FString Final = Path / Leaf;
    if (!WriteNew(Temp, Data, Size)) return false;
    if (::MoveFileExW(*Temp, *Final, MOVEFILE_WRITE_THROUGH | (bReplace ? MOVEFILE_REPLACE_EXISTING : 0))) return true;
    ::DeleteFileW(*Temp);
    return false;
}

bool Publish(const FString& Id, const FString& Receipt)
{
    const FTCHARToUTF8 Encoded(*Receipt);
    return PublishAtomic(Id, TEXT("result.json"), Encoded.Get(), Encoded.Length(), true);
}

bool PublishFrame(const FString& Id, bool bBefore, const TArray64<uint8>& Png)
{
    return Png.Num() > 0 && Png.Num() <= 8 * 1024 * 1024 && Approved(Id) &&
        PublishAtomic(Id, bBefore ? TEXT("before.png") : TEXT("after.png"), Png.GetData(), static_cast<DWORD>(Png.Num()), false);
}
}

#include "Windows/HideWindowsPlatformTypes.h"
