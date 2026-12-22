@{
    Severity = @('Error', 'Warning')
    ExcludeRules = @(
        # CI build/packaging/verification scripts intentionally use Write-Host
        # for GitHub Actions ::error:: annotations and progress logs rather than
        # emitting objects to the PowerShell pipeline.
        'PSAvoidUsingWriteHost'
    )
}
