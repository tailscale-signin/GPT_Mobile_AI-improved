#include "NexusInbox.h"

#if WITH_DEV_AUTOMATION_TESTS
#include "NexusStudioToolset.h"
#include "Misc/AutomationTest.h"
#include "Serialization/JsonReader.h"
#include "Serialization/JsonSerializer.h"

IMPLEMENT_SIMPLE_AUTOMATION_TEST(FNexusStudioHandoffTest, "NexusLink.Studio.Handoff",
    EAutomationTestFlags::EditorContext | EAutomationTestFlags::EngineFilter)

bool FNexusStudioHandoffTest::RunTest(const FString& Parameters)
{
    using namespace NexusLink::Inbox;
    const FString Id = TEXT("d1a1beef-5151-4453-bfca-7a5b741c01aa");
    const FString Session = TEXT("0123456789abcdef0123456789abcdef");
    TArray<uint8> Known = {97, 98, 99};
    const FString Hash = Digest(Known);
    TestEqual(TEXT("Windows SHA256 provider"), Hash,
        FString(TEXT("ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad")));

    const FString InvalidId = TEXT("../no_job");
    TArray<uint8> Original;
    TestFalse(TEXT("Reject invalid inbox before reading"), ReadRequest(InvalidId, Session, Original).IsValid());
    TestTrue(TEXT("Unavailable handoff fails closed"), Cancelled(InvalidId));
    TestFalse(TEXT("Cannot claim unavailable handoff"), Claim(InvalidId, Known));
    TestFalse(TEXT("No approval for invalid inbox"), Approved(InvalidId));

    const auto Plan = MakeShared<FJsonObject>();
    Plan->SetStringField(TEXT("id"), Id);
    Plan->SetStringField(TEXT("session"), Session);
    Plan->SetNumberField(TEXT("bytes"), 1000);
    Plan->SetStringField(TEXT("sha256"), Hash);
    Plan->SetStringField(TEXT("name"), TEXT("Kestrel_04"));
    Plan->SetNumberField(TEXT("heightCm"), 90);
    Plan->SetNumberField(TEXT("slot"), -1);
    Plan->SetNumberField(TEXT("yaw"), -90);
    Plan->SetNumberField(TEXT("roughness"), 50);
    Plan->SetBoolField(TEXT("capture"), false);
    Plan->SetStringField(TEXT("placement"), TEXT("surface"));
    Plan->SetStringField(TEXT("shot"), TEXT("turntable"));
    Plan->SetStringField(TEXT("collision"), TEXT("box"));
    for (const TCHAR* Target : {TEXT("desktop"), TEXT("vr"), TEXT("mobile")})
    {
        Plan->SetStringField(TEXT("target"), Target);
        TestTrue(TEXT("Supported target"), Validate(*Plan, Id, Session));
    }
    Plan->SetStringField(TEXT("target"), TEXT("Mobile"));
    TestFalse(TEXT("Case-sensitive target"), Validate(*Plan, Id, Session));
    Plan->SetStringField(TEXT("target"), TEXT("mobile"));
    TestFalse(TEXT("Wrong session"), Validate(*Plan, Id, TEXT("11111111111111111111111111111111")));
    TestFalse(TEXT("Wrong job"), Validate(*Plan, TEXT("d1a1beef-5151-4453-bfca-7a5b741c01ab"), Session));
    Plan->SetStringField(TEXT("source"), TEXT("unexpected"));
    TestFalse(TEXT("Extra field"), Validate(*Plan, Id, Session));
    Plan->RemoveField(TEXT("source"));
    Plan->SetStringField(TEXT("capture"), TEXT("true"));
    TestFalse(TEXT("Capture must be boolean"), Validate(*Plan, Id, Session));
    Plan->SetBoolField(TEXT("capture"), true);
    Plan->SetNumberField(TEXT("yaw"), 0.5);
    TestFalse(TEXT("Fractional yaw"), Validate(*Plan, Id, Session));
    Plan->SetNumberField(TEXT("yaw"), 0);
    Plan->SetNumberField(TEXT("bytes"), NexusLink::MaxBytes + 1);
    TestFalse(TEXT("Oversized file"), Validate(*Plan, Id, Session));
    Plan->SetNumberField(TEXT("bytes"), NexusLink::MaxBytes);
    Plan->SetStringField(TEXT("placement"), TEXT("none"));
    TestFalse(TEXT("Shot needs a subject"), Validate(*Plan, Id, Session));
    Plan->SetStringField(TEXT("shot"), TEXT("none"));
    Plan->SetNumberField(TEXT("yaw"), 20);
    TestFalse(TEXT("Yaw needs a subject"), Validate(*Plan, Id, Session));
    Plan->SetNumberField(TEXT("yaw"), 0);
    Plan->SetNumberField(TEXT("roughness"), -1);
    Plan->SetNumberField(TEXT("slot"), 1);
    TestFalse(TEXT("Preserve cannot name a slot"), Validate(*Plan, Id, Session));
    Plan->SetNumberField(TEXT("slot"), -1);
    Plan->SetStringField(TEXT("placement"), TEXT("delete"));
    TestFalse(TEXT("Placement allowlist"), Validate(*Plan, Id, Session));
    Plan->SetStringField(TEXT("placement"), TEXT("replace"));
    TestTrue(TEXT("Upper byte bound"), Validate(*Plan, Id, Session));
    Plan->SetStringField(TEXT("name"), TEXT("../device"));
    TestFalse(TEXT("Unsafe name"), Validate(*Plan, Id, Session));
    const FString Rejected = UNexusStudioToolset::SubmitStudioJob(InvalidId);
    TSharedPtr<FJsonObject> Result;
    if (TestTrue(TEXT("Tool returns JSON"), FJsonSerializer::Deserialize(TJsonReaderFactory<>::Create(Rejected), Result) && Result.IsValid()))
    {
        TestFalse(TEXT("Tool rejects paths"), Result->GetBoolField(TEXT("accepted")));
    }
    return true;
}
#endif
