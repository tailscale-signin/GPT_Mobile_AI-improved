#include "NexusGlb.h"

#if WITH_DEV_AUTOMATION_TESTS
#include "Containers/StringConv.h"
#include "Misc/AutomationTest.h"

namespace NexusLink
{
// Minimal unindexed triangle. Additional fields exercise restrictions separately.
static TArray<uint8> Triangle(const FString& ExtraFields = FString(),
                              const FString& From = FString(), const FString& To = FString())
{
    FString Json = TEXT("{\"asset\":{\"version\":\"2.0\"},\"scene\":0,\"scenes\":[{\"nodes\":[0]}],")
        TEXT("\"nodes\":[{\"mesh\":0}],\"meshes\":[{\"primitives\":[{\"attributes\":{\"POSITION\":0}}]}],")
        TEXT("\"buffers\":[{\"byteLength\":36}],\"bufferViews\":[{\"buffer\":0,\"byteLength\":36}],")
        TEXT("\"accessors\":[{\"bufferView\":0,\"componentType\":5126,\"count\":3,\"type\":\"VEC3\",")
        TEXT("\"min\":[0,0,0],\"max\":[1,1,0]}]");
    if (!From.IsEmpty()) Json.ReplaceInline(*From, *To, ESearchCase::CaseSensitive);
    Json += ExtraFields + TEXT("}");
    while (Json.Len() % 4) { Json += TEXT(" "); }
    const FTCHARToUTF8 Encoded(*Json);
    TArray<uint8> Glb;
    const auto AppendWord = [&Glb](uint32 Value)
    {
        for (int Shift = 0; Shift < 32; Shift += 8)
        {
            Glb.Add(static_cast<uint8>(Value >> Shift));
        }
    };
    AppendWord(0x46546C67);
    AppendWord(2);
    AppendWord(28 + Encoded.Length() + 36);
    AppendWord(Encoded.Length());
    AppendWord(0x4E4F534A);
    Glb.Append(reinterpret_cast<const uint8*>(Encoded.Get()), Encoded.Length());
    AppendWord(36);
    AppendWord(0x004E4942);
    for (int Axis = 0; Axis < 9; ++Axis)
    {
        AppendWord(Axis == 3 || Axis == 7 ? 0x3F800000u : 0u);
    }
    return Glb;
}
}

IMPLEMENT_SIMPLE_AUTOMATION_TEST(FNexusGlbProfileTest, "NexusLink.Import.GlbProfile",
    EAutomationTestFlags::EditorContext | EAutomationTestFlags::EngineFilter)

bool FNexusGlbProfileTest::RunTest(const FString& Parameters)
{
    using namespace NexusLink;
    FReview Review;
    TArray<uint8> Data = Triangle();
    TestTrue(TEXT("Embedded triangle"), CheckGlb(Data, Review).IsEmpty());
    TestEqual(TEXT("One mesh"), Review.Meshes, 1);
    TestEqual(TEXT("No images"), Review.Images, 0);
    TestEqual(TEXT("Sampled positions"), Review.Preview.Num(), 3);
    if (Review.Preview.Num() == 3) TestEqual(TEXT("Position readback"), Review.Preview[1].X, 1.0f);
    TestEqual(TEXT("Triangle count"), Review.Triangles, 1);
    TestEqual(TEXT("Vertex count"), Review.Vertices, 3);
    const auto Edit = [](const TCHAR* From, const TCHAR* To) { return Triangle(FString(), From, To); };
    TestTrue(TEXT("Two instances"), CheckGlb(Edit(TEXT("\"nodes\":[{\"mesh\":0}]"),
        TEXT("\"nodes\":[{\"mesh\":0,\"children\":[1]},{\"mesh\":0}]")), Review).IsEmpty());
    TestEqual(TEXT("Count each instance"), Review.Triangles, 2);
    TestEqual(TEXT("Count instanced vertices"), Review.Vertices, 6);
    TestFalse(TEXT("Cycle"), CheckGlb(Edit(TEXT("\"mesh\":0"), TEXT("\"mesh\":0,\"children\":[0]")), Review).IsEmpty());
    TestFalse(TEXT("Missing position accessor"), CheckGlb(Edit(TEXT("\"POSITION\":0"), TEXT("\"POSITION\":4")), Review).IsEmpty());
    TestFalse(TEXT("Fractional offset"), CheckGlb(Edit(TEXT("\"buffer\":0"), TEXT("\"buffer\":0,\"byteOffset\":0.25")), Review).IsEmpty());
    TestFalse(TEXT("Normalized floats"), CheckGlb(Edit(TEXT("\"count\":3"), TEXT("\"count\":3,\"normalized\":true")), Review).IsEmpty());
    TestFalse(TEXT("Too short for positions"), CheckGlb(Edit(TEXT("\"count\":3"), TEXT("\"count\":6")), Review).IsEmpty());
    TestFalse(TEXT("Line mode"), CheckGlb(Edit(TEXT("\"attributes\":"), TEXT("\"mode\":1,\"attributes\":")), Review).IsEmpty());
    Data[Data.Num() - 1] = 0x7f;
    Data[Data.Num() - 2] = 0xc0;
    TestFalse(TEXT("Nonfinite last coordinate"), CheckGlb(Data, Review).IsEmpty());
    Data = Triangle();
    Data[12] = 0xFF;
    TestFalse(TEXT("Misaligned JSON"), CheckGlb(Data, Review).IsEmpty());
    Data = Triangle();
    Data[15] = 0xFF;
    TestFalse(TEXT("Oversized JSON"), CheckGlb(Data, Review).IsEmpty());
    Data = Triangle();
    Data.SetNum(24);
    TestFalse(TEXT("Truncated GLB"), CheckGlb(Data, Review).IsEmpty());
    TestFalse(TEXT("External image"), CheckGlb(Triangle(TEXT(",\"images\":[{\"uri\":\"other.png\"}]")), Review).IsEmpty());
    TestFalse(TEXT("Skin"), CheckGlb(Triangle(TEXT(",\"skins\":[{}]")), Review).IsEmpty());
    TestFalse(TEXT("Animation"), CheckGlb(Triangle(TEXT(",\"animations\":[{}]")), Review).IsEmpty());
    TestFalse(TEXT("Required extension"), CheckGlb(Triangle(TEXT(",\"extensionsRequired\":[\"TEST_unknown\"]")), Review).IsEmpty());
    return true;
}
#endif
